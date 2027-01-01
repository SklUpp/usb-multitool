/* SPDX-License-Identifier: GPL-2.0-or-later */
/*
 * EXT2/3/4 engine over usb_block using pinned lwext4.
 * Relative LBAs only. Dirty/unsupported features refuse instead of risky write.
 */
#include <errno.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* Prefer abort-on-assert over silent while(1) hang on Android. */
#ifndef CONFIG_USE_DEFAULT_CFG
#define CONFIG_USE_DEFAULT_CFG 1
#endif
#ifndef CONFIG_DEBUG_ASSERT
#define CONFIG_DEBUG_ASSERT 0
#endif
#ifndef CONFIG_EXT4_MOUNTPOINTS_COUNT
#define CONFIG_EXT4_MOUNTPOINTS_COUNT 8
#endif

#include <stdbool.h>
#include <ext4.h>
#include <ext4_blockdev.h>
#include <ext4_errno.h>
#include <ext4_fs.h>
#include <ext4_mkfs.h>
#include <ext4_super.h>
#include <ext4_types.h>

#include "ext_engine.h"
#include "usb_block.h"

#define EXT_MP_MAX 8
#define EXT_NAME_MAX 32
#define EXT_PATH_MAX 768

#if defined(PTHREAD_MUTEX_RECURSIVE)
#define EXT_RECURSIVE_MUTEX PTHREAD_MUTEX_RECURSIVE
#elif defined(PTHREAD_MUTEX_RECURSIVE_NP)
#define EXT_RECURSIVE_MUTEX PTHREAD_MUTEX_RECURSIVE_NP
#else
#define EXT_RECURSIVE_MUTEX 1
#endif

typedef struct ExtVolumeContext {
	uint64_t block_handle;
	UsbBlockOps ops_value;
	UsbBlockOps *ops;
	struct ext4_blockdev bdev;
	struct ext4_blockdev_iface iface;
	pthread_mutex_t io_mu;
	uint8_t *ph_bbuf;
	char dev_name[EXT_NAME_MAX];
	char mount_point[EXT_NAME_MAX];
	bool read_only;
	bool mounted;
	bool registered;
	/* Set by any failed block transfer. lwext4's directory iterator reports
	 * an I/O failure as end-of-directory, so list() must check this to avoid
	 * returning a short listing as if it were complete. */
	bool io_error;
} ExtVolumeContext;

/* Serializes every public engine operation (mount/close always did).
 * lwext4 keeps global mount/device state and is not safe for concurrent
 * operations, and holding g_ext_mu for the whole call is what makes
 * from_handle() sound: close cannot drop the slot or free the volume
 * while another thread is mid-operation. Lock order is always
 * g_ext_mu -> g_ext_read_mu -> io_mu; block callbacks only touch the
 * transport, never re-enter the engine, so this cannot deadlock. */
static pthread_mutex_t g_ext_mu = PTHREAD_MUTEX_INITIALIZER;
static ExtVolumeContext *g_slots[EXT_MP_MAX];
static uint32_t g_slot_gen[EXT_MP_MAX];

/*
 * Sequential reads keep one ext4 file open; a random offset seeks it and a
 * different path/volume reopens. Mutations and close flush it first.
 */
typedef struct {
	int active;
	ExtVolumeContext *volume;
	ext4_file file;
	char path[EXT_PATH_MAX];
	uint64_t next;
} ExtReadSession;

static ExtReadSession g_ext_read;
static pthread_mutex_t g_ext_read_mu = PTHREAD_MUTEX_INITIALIZER;

static void close_ext_read_session_locked(void)
{
	if (!g_ext_read.active) return;
	(void)ext4_fclose(&g_ext_read.file);
	g_ext_read.active = 0;
}

static void close_ext_read_session_for(ExtVolumeContext *v)
{
	pthread_mutex_lock(&g_ext_read_mu);
	if (g_ext_read.active && g_ext_read.volume == v) close_ext_read_session_locked();
	pthread_mutex_unlock(&g_ext_read_mu);
}

static int map_lw(int rc)
{
	if (rc == EOK) return 0;
	if (rc < 0) return rc;
	return -rc;
}

int ext_utf16_to_utf8(const uint16_t *in, size_t in_len, char *out, size_t out_cap)
{
	size_t used = 0;
	if (!out || out_cap == 0) return -1;
	if (!in && in_len != 0) return -1;
	for (size_t i = 0; i < in_len; i++) {
		uint32_t cp = in[i];
		if (cp >= 0xD800 && cp <= 0xDBFF) {
			if (i + 1 >= in_len) return -1;
			uint32_t low = in[i + 1];
			if (low < 0xDC00 || low > 0xDFFF) return -1;
			cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
			i++;
		} else if (cp >= 0xDC00 && cp <= 0xDFFF) {
			return -1; /* unpaired low surrogate */
		}
		char buf[4];
		size_t n;
		if (cp < 0x80) {
			buf[0] = (char)cp;
			n = 1;
		} else if (cp < 0x800) {
			buf[0] = (char)(0xC0 | (cp >> 6));
			buf[1] = (char)(0x80 | (cp & 0x3F));
			n = 2;
		} else if (cp < 0x10000) {
			buf[0] = (char)(0xE0 | (cp >> 12));
			buf[1] = (char)(0x80 | ((cp >> 6) & 0x3F));
			buf[2] = (char)(0x80 | (cp & 0x3F));
			n = 3;
		} else {
			buf[0] = (char)(0xF0 | (cp >> 18));
			buf[1] = (char)(0x80 | ((cp >> 12) & 0x3F));
			buf[2] = (char)(0x80 | ((cp >> 6) & 0x3F));
			buf[3] = (char)(0x80 | (cp & 0x3F));
			n = 4;
		}
		/* Always keep room for the terminator so callers can use strlen only when valid. */
		if (used + n + 1 > out_cap) return -1;
		memcpy(out + used, buf, n);
		used += n;
	}
	out[used] = '\0';
	return (int)used;
}

static int bdev_open(struct ext4_blockdev *bdev)
{
	(void)bdev;
	return EOK;
}

static int bdev_close(struct ext4_blockdev *bdev)
{
	(void)bdev;
	return EOK;
}

/* ponytail: per-volume recursive mutex; ceiling is single-volume serialization; upgrade to fine-grained bdev locks when multi-thread per-volume I/O needed */
static int bdev_lock(struct ext4_blockdev *bdev)
{
	ExtVolumeContext *v = bdev && bdev->bdif ? (ExtVolumeContext *)bdev->bdif->p_user : NULL;
	return v ? pthread_mutex_lock(&v->io_mu) : EIO;
}

static int bdev_unlock(struct ext4_blockdev *bdev)
{
	ExtVolumeContext *v = bdev && bdev->bdif ? (ExtVolumeContext *)bdev->bdif->p_user : NULL;
	return v ? pthread_mutex_unlock(&v->io_mu) : EIO;
}

static int bdev_bread(struct ext4_blockdev *bdev, void *buf, uint64_t blk_id,
		      uint32_t blk_cnt)
{
	ExtVolumeContext *v = (ExtVolumeContext *)bdev->bdif->p_user;
	if (!v) return EIO;
	if (usb_block_read(v->block_handle, blk_id, buf, blk_cnt) != 0) {
		v->io_error = true;
		return EIO;
	}
	return EOK;
}

static int bdev_bwrite(struct ext4_blockdev *bdev, const void *buf,
		       uint64_t blk_id, uint32_t blk_cnt)
{
	ExtVolumeContext *v = (ExtVolumeContext *)bdev->bdif->p_user;
	if (!v) return EIO;
	if (v->read_only) return EROFS;
	if (usb_block_write(v->block_handle, blk_id, buf, blk_cnt) != 0) {
		v->io_error = true;
		return EIO;
	}
	return EOK;
}

static void free_volume(ExtVolumeContext *v)
{
	if (!v) return;
	pthread_mutex_destroy(&v->io_mu);
	free(v->ph_bbuf);
	free(v);
}

static ExtVolumeContext *alloc_volume(uint64_t block_handle, bool read_only)
{
	UsbBlockOps ops_snapshot;
	UsbBlockOps *ops = usb_block_snapshot(block_handle, &ops_snapshot) == 0 ? &ops_snapshot : NULL;
	if (!ops || ops->sector_size < 512 || ops->sector_count == 0 ||
	    ops->sector_count > UINT64_MAX / (uint64_t)ops->sector_size) return NULL;

	ExtVolumeContext *v = calloc(1, sizeof(*v));
	if (!v) return NULL;
	pthread_mutexattr_t attr;
	pthread_mutexattr_init(&attr);
	if (pthread_mutexattr_settype(&attr, EXT_RECURSIVE_MUTEX) != 0 ||
	    pthread_mutex_init(&v->io_mu, &attr) != 0) {
		pthread_mutexattr_destroy(&attr);
		free(v);
		return NULL;
	}
	pthread_mutexattr_destroy(&attr);
	v->ph_bbuf = calloc(1, ops->sector_size);
	if (!v->ph_bbuf) {
		pthread_mutex_destroy(&v->io_mu);
		free(v);
		return NULL;
	}
	v->block_handle = block_handle;
	v->ops_value = ops_snapshot;
	v->ops = &v->ops_value;
	v->read_only = read_only;

	v->iface.open = bdev_open;
	v->iface.bread = bdev_bread;
	v->iface.bwrite = bdev_bwrite;
	v->iface.close = bdev_close;
	v->iface.lock = bdev_lock;
	v->iface.unlock = bdev_unlock;
	v->iface.ph_bsize = ops->sector_size;
	v->iface.ph_bcnt = ops->sector_count;
	v->iface.ph_bbuf = v->ph_bbuf;
	v->iface.p_user = v;

	v->bdev.bdif = &v->iface;
	v->bdev.part_offset = 0;
	v->bdev.part_size = (uint64_t)ops->sector_size * ops->sector_count;
	return v;
}

static int take_slot(ExtVolumeContext *v)
{
	for (int i = 0; i < EXT_MP_MAX; i++) {
		if (g_slots[i] == NULL) {
			g_slots[i] = v;
			g_slot_gen[i]++;
			if (g_slot_gen[i] == 0) g_slot_gen[i] = 1;
			snprintf(v->dev_name, sizeof(v->dev_name), "usbext%d", i);
			/* lwext4 requires a trailing slash on mount_point (else ENOTSUP). */
			snprintf(v->mount_point, sizeof(v->mount_point), "/mp%d/", i);
			return 0;
		}
	}
	return -ENOMEM;
}

static void drop_slot(ExtVolumeContext *v)
{
	for (int i = 0; i < EXT_MP_MAX; i++) {
		if (g_slots[i] == v) {
			g_slots[i] = NULL;
			return;
		}
	}
}

static uint64_t handle_of(ExtVolumeContext *v)
{
	for (int i = 0; i < EXT_MP_MAX; i++) {
		if (g_slots[i] == v) {
			return ((uint64_t)g_slot_gen[i] << 32) | (uint32_t)i;
		}
	}
	return 0;
}

/* Caller must hold g_ext_mu. */
static ExtVolumeContext *from_handle(uint64_t h)
{
	uint32_t idx = (uint32_t)h;
	uint32_t gen = (uint32_t)(h >> 32);
	if (h == 0 || gen == 0 || idx >= EXT_MP_MAX) return NULL;
	if (gen != g_slot_gen[idx]) return NULL;
	return g_slots[idx];
}

/* Build mount_point + user path into out. User path may be "/" or "/foo". */
static int join_path(char *out, size_t out_sz, const ExtVolumeContext *v,
		     const char *path)
{
	const char *p = path ? path : "/";
	while (*p == '/') p++;
	int n;
	if (*p == '\0') {
		n = snprintf(out, out_sz, "%s", v->mount_point);
	} else {
		/* mount_point already ends with '/' */
		n = snprintf(out, out_sz, "%s%s", v->mount_point, p);
	}
	if (n < 0 || (size_t)n >= out_sz) return -ENAMETOOLONG;
	return 0;
}

/* Read on-disk superblock BEFORE mount. Never call after ext4_mount:
 * rw mount mutates s_state to ERROR_FS in memory and on disk. */
static int refuse_if_dirty_or_unsupported_sb(struct ext4_sblock *sb)
{
	if (!sb || !ext4_sb_check(sb)) return -ENOTSUP;

	uint32_t incom = ext4_get32(sb, features_incompatible);
	/* lwext4 ignores RECOVER in feature checks — we must not. */
	if (incom & EXT4_FINCOM_RECOVER) return -EBUSY;

	uint16_t state = ext4_get16(sb, state);
	/* On-disk ERROR_FS / ORPHAN means prior unclean session (journal-less
	 * crash, or orphan recovery pending). Refuse — do not auto-recover. */
	if (state & (EXT4_SUPERBLOCK_STATE_ERROR_FS |
		     EXT4_SUPERBLOCK_STATE_ORPHAN_FS)) {
		return -EBUSY;
	}

	uint32_t unsupported =
		incom & ~(CONFIG_SUPPORTED_FINCOM | EXT_FINCOM_IGNORED);
	if (unsupported) return -ENOTSUP;

	/* Fail-closed on unsupported ro_compat: lwext4 would silently force
	 * read-only; that looks like a successful mount while writes EROFS. */
	uint32_t rocom = ext4_get32(sb, features_read_only);
	uint32_t unsupported_ro = rocom & ~CONFIG_SUPPORTED_FRO_COM;
	if (unsupported_ro) return -ENOTSUP;
	return 0;
}

static int precheck_superblock(ExtVolumeContext *v)
{
	struct ext4_sblock sb;
	memset(&sb, 0, sizeof(sb));
	/* ext4_sb_read needs ph_refctr > 0 (ext4_block_init). Fini after so
	 * a rejected mount never leaves the bdev open; ext4_mount re-inits. */
	int rc = ext4_block_init(&v->bdev);
	if (rc != EOK) return map_lw(rc);
	rc = ext4_sb_read(&v->bdev, &sb);
	(void)ext4_block_fini(&v->bdev);
	if (rc != EOK) return map_lw(rc);
	return refuse_if_dirty_or_unsupported_sb(&sb);
}

uint64_t ext_engine_mount(uint64_t block_handle, bool read_only, int *out_errno)
{
	if (out_errno) *out_errno = 0;
	ExtVolumeContext *v = alloc_volume(block_handle, read_only);
	if (!v) {
		if (out_errno) *out_errno = EINVAL;
		return 0;
	}

	pthread_mutex_lock(&g_ext_mu);
	int rc = take_slot(v);
	if (rc != 0) {
		pthread_mutex_unlock(&g_ext_mu);
		free_volume(v);
		if (out_errno) *out_errno = -rc;
		return 0;
	}

	rc = ext4_device_register(&v->bdev, v->dev_name);
	if (rc != EOK) {
		drop_slot(v);
		pthread_mutex_unlock(&g_ext_mu);
		free_volume(v);
		if (out_errno) *out_errno = rc > 0 ? rc : -rc;
		return 0;
	}
	v->registered = true;

	/* Pre-mount dirty/feature check — no sb write on reject. */
	rc = precheck_superblock(v);
	if (rc != 0) {
		ext4_device_unregister(v->dev_name);
		v->registered = false;
		drop_slot(v);
		pthread_mutex_unlock(&g_ext_mu);
		free_volume(v);
		if (out_errno) *out_errno = -rc;
		return 0;
	}

	rc = ext4_mount(v->dev_name, v->mount_point, read_only);
	if (rc != EOK) {
		ext4_device_unregister(v->dev_name);
		v->registered = false;
		drop_slot(v);
		pthread_mutex_unlock(&g_ext_mu);
		free_volume(v);
		if (out_errno) *out_errno = rc > 0 ? rc : -rc;
		return 0;
	}
	v->mounted = true;

	/* RW: start journal when FS advertises HAS_JOURNAL. No-op EOK when the
	 * feature is absent (our journal-less mkfs). Fail-closed on start error:
	 * continuing would allow metadata writes with jbd_journal=NULL and no
	 * transaction protection. Umount tears down s_mp before free (patched). */
	if (!read_only) {
		rc = ext4_journal_start(v->mount_point);
		if (rc != EOK) {
			int jerr = rc > 0 ? rc : -rc;
			(void)ext4_umount(v->mount_point);
			v->mounted = false;
			/* Best-effort VALID_FS push after the aborted RW mount. */
			(void)usb_block_sync(v->block_handle);
			if (v->registered) {
				(void)ext4_device_unregister(v->dev_name);
				v->registered = false;
			}
			drop_slot(v);
			pthread_mutex_unlock(&g_ext_mu);
			free_volume(v);
			if (out_errno) *out_errno = jerr;
			return 0;
		}
	}

	uint64_t handle = handle_of(v);
	pthread_mutex_unlock(&g_ext_mu);
	return handle;
}

static int ext_engine_close_locked(uint64_t vol_handle)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v) return -EINVAL;

	int first_err = 0;
	close_ext_read_session_for(v);
	if (v->mounted) {
		if (!v->read_only) {
			int rc = ext4_cache_flush(v->mount_point);
			if (rc != EOK && first_err == 0) first_err = map_lw(rc);
			rc = ext4_journal_stop(v->mount_point);
			if (rc != EOK && first_err == 0) first_err = map_lw(rc);
		}
		/* umount must clear s_mp even when sb write fails (patched
		 * lwext4). Freeing with a live mountpoint is UAF on remount. */
		int rc = ext4_umount(v->mount_point);
		if (rc != EOK && first_err == 0) first_err = map_lw(rc);
		v->mounted = false;
	}
	/* Push umount sb write (VALID_FS) through to media when it landed.
	 * A read-only mount never wrote it, and writes are rejected with EROFS;
	 * keep teardown I/O-free so a detached endpoint cannot fail the close. */
	if (!v->read_only && usb_block_sync(v->block_handle) != 0 && first_err == 0) {
		first_err = -EIO;
	}
	if (v->registered) {
		(void)ext4_device_unregister(v->dev_name);
		v->registered = false;
	}
	drop_slot(v);
	/* Slot dropped and g_ext_mu held for the whole operation: no other
	 * thread can hold or re-acquire this volume, so freeing is safe. */
	free_volume(v);
	return first_err;
}

int ext_engine_close(uint64_t vol_handle)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_close_locked(vol_handle);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_sync_locked(uint64_t vol_handle)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v || !v->mounted) return -EINVAL;
	int rc = ext4_cache_flush(v->mount_point);
	if (rc != EOK) return map_lw(rc);
	if (usb_block_sync(v->block_handle) != 0) return -EIO;
	return 0;
}

int ext_engine_sync(uint64_t vol_handle)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_sync_locked(vol_handle);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_usage_locked(uint64_t vol_handle, uint64_t *out_total_bytes,
		     uint64_t *out_free_bytes)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	struct ext4_mount_stats stats;
	int rc;

	if (!v || !v->mounted || !out_total_bytes || !out_free_bytes) return -EINVAL;
	memset(&stats, 0, sizeof(stats));
	/* Reads the cached superblock/group counters; no allocation, no journal. */
	rc = ext4_mount_point_stats(v->mount_point, &stats);
	if (rc != EOK) return map_lw(rc);

	if (stats.block_size == 0 ||
	    stats.blocks_count > UINT64_MAX / (uint64_t)stats.block_size ||
	    stats.blocks_count > v->bdev.part_size / (uint64_t)stats.block_size ||
	    stats.free_blocks_count > stats.blocks_count) {
		return -EIO;
	}
	*out_total_bytes = stats.blocks_count * (uint64_t)stats.block_size;
	*out_free_bytes = stats.free_blocks_count * (uint64_t)stats.block_size;
	return 0;
}

int ext_engine_usage(uint64_t vol_handle, uint64_t *out_total_bytes, uint64_t *out_free_bytes)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_usage_locked(vol_handle, out_total_bytes, out_free_bytes);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_list_locked(uint64_t vol_handle, const char *path,
		    ExtDirEntry **out_entries, size_t *out_count)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v || !v->mounted || !out_entries || !out_count) return -EINVAL;
	*out_entries = NULL;
	*out_count = 0;

	char full[EXT_PATH_MAX];
	int j = join_path(full, sizeof(full), v, path);
	if (j != 0) return j;

	v->io_error = false;
	ext4_dir dir;
	int rc = ext4_dir_open(&dir, full);
	if (rc != EOK) return map_lw(rc);

	ExtDirEntry *arr = NULL;
	size_t cap = 0, n = 0;
	const ext4_direntry *de;
	while ((de = ext4_dir_entry_next(&dir)) != NULL) {
		if (de->name_length == 0) continue;
		if (de->name[0] == '.' &&
		    (de->name_length == 1 ||
		     (de->name_length == 2 && de->name[1] == '.'))) {
			continue;
		}
		if (n >= EXT_LIST_MAX_ENTRIES) {
			free(arr);
			ext4_dir_close(&dir);
			return -EOVERFLOW;
		}
		if (n == cap) {
			size_t ncap = cap ? cap * 2 : 16;
			ExtDirEntry *na = realloc(arr, ncap * sizeof(*na));
			if (!na) {
				free(arr);
				ext4_dir_close(&dir);
				return -ENOMEM;
			}
			arr = na;
			cap = ncap;
		}
		size_t copy = de->name_length;
		if (copy >= EXT_DIR_ENTRY_NAME_MAX) copy = EXT_DIR_ENTRY_NAME_MAX - 1;
		memcpy(arr[n].name, de->name, copy);
		arr[n].name[copy] = '\0';
		arr[n].is_directory = (de->inode_type == EXT4_DE_DIR);
		arr[n].size = 0;
		if (!arr[n].is_directory) {
			uint64_t size = 0;
			/* The iterator already carries the inode number; reading it
			 * directly avoids a per-entry path walk over USB. */
			if (ext4_dir_entry_get_size(&dir, de->inode, &size) == EOK)
				arr[n].size = size;
		}
		n++;
	}
	ext4_dir_close(&dir);
	/* ext4_dir_entry_next() returns NULL on an I/O error too: a short
	 * listing must never masquerade as a complete one. */
	if (v->io_error) {
		free(arr);
		return -EIO;
	}
	*out_entries = arr;
	*out_count = n;
	return 0;
}

int ext_engine_list(uint64_t vol_handle, const char *path,
		    ExtDirEntry **out_entries, size_t *out_count)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_list_locked(vol_handle, path, out_entries, out_count);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_stat_locked(uint64_t vol_handle, const char *path, ExtStat *out_stat)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v || !v->mounted || !path || !out_stat) return -EINVAL;
	memset(out_stat, 0, sizeof(*out_stat));

	char full[EXT_PATH_MAX];
	int j = join_path(full, sizeof(full), v, path);
	if (j != 0) return j;

	ext4_file f;
	int rc = ext4_fopen(&f, full, "r");
	if (rc == EOK) {
		out_stat->is_directory = false;
		out_stat->size = ext4_fsize(&f);
		ext4_fclose(&f);
		return 0;
	}
	ext4_dir d;
	rc = ext4_dir_open(&d, full);
	if (rc == EOK) {
		out_stat->is_directory = true;
		out_stat->size = 0;
		ext4_dir_close(&d);
		return 0;
	}
	return map_lw(rc);
}

int ext_engine_stat(uint64_t vol_handle, const char *path, ExtStat *out_stat)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_stat_locked(vol_handle, path, out_stat);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_read_locked(uint64_t vol_handle, const char *path, uint64_t offset,
		    void *buf, size_t count, size_t *out_read)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v || !v->mounted || !path || !out_read || (!buf && count != 0)) return -EINVAL;
	*out_read = 0;
	if (count == 0) return 0;

	char full[EXT_PATH_MAX];
	int j = join_path(full, sizeof(full), v, path);
	if (j != 0) return j;

	int rc = 0;
	pthread_mutex_lock(&g_ext_read_mu);
	if (!g_ext_read.active ||
	    g_ext_read.volume != v ||
	    strcmp(g_ext_read.path, full) != 0) {
		close_ext_read_session_locked();
		int open_rc = ext4_fopen(&g_ext_read.file, full, "rb");
		if (open_rc != EOK) {
			rc = map_lw(open_rc);
			goto done;
		}
		g_ext_read.active = 1;
		g_ext_read.volume = v;
		strncpy(g_ext_read.path, full, sizeof(g_ext_read.path) - 1);
		g_ext_read.path[sizeof(g_ext_read.path) - 1] = '\0';
		g_ext_read.next = 0;
	}
	if (offset != g_ext_read.next) {
		int seek_rc = ext4_fseek(&g_ext_read.file, (int64_t)offset, SEEK_SET);
		if (seek_rc != EOK) {
			close_ext_read_session_locked();
			rc = map_lw(seek_rc);
			goto done;
		}
		g_ext_read.next = offset;
	}
	size_t got = 0;
	int read_rc = ext4_fread(&g_ext_read.file, buf, count, &got);
	if (read_rc != EOK) {
		close_ext_read_session_locked();
		rc = map_lw(read_rc);
		goto done;
	}
	g_ext_read.next = offset + (uint64_t)got;
	*out_read = got;

done:
	pthread_mutex_unlock(&g_ext_read_mu);
	return rc;
}

int ext_engine_read(uint64_t vol_handle, const char *path, uint64_t offset,
		    void *buf, size_t count, size_t *out_read)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_read_locked(vol_handle, path, offset, buf, count, out_read);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_write_exclusive_locked(uint64_t vol_handle, const char *path, uint64_t offset,
                               const void *buf, size_t count, bool create,
                               bool exclusive_create, size_t *out_written)
{
    ExtVolumeContext *v = from_handle(vol_handle);
    if (!v || !v->mounted || !path || !out_written || (!buf && count != 0)) return -EINVAL;
    *out_written = 0;
    if (v->read_only) return -EROFS;
    close_ext_read_session_for(v);

    char full[EXT_PATH_MAX];
    int j = join_path(full, sizeof(full), v, path);
    if (j != 0) return j;

    /* O_EXCL is passed to lwext4's atomic directory insertion path. */
    const char *flags;
    if (exclusive_create) {
        flags = NULL;
    } else if (create && offset == 0) {
        flags = "w+b";
    } else {
        flags = "r+b";
    }

    ext4_file f;
    int rc;
    if (exclusive_create) {
        rc = ext4_fopen2(&f, full, O_RDWR | O_CREAT | O_EXCL);
    } else {
        rc = ext4_fopen(&f, full, flags);
    }
    if (rc == ENOENT && create && offset != 0 && !exclusive_create) {
        /* Only a missing file may be created; EIO/EACCES must not truncate. */
        rc = ext4_fopen(&f, full, "w+b");
    }
    if (rc != EOK) return map_lw(rc);
    if (offset != 0) {
        rc = ext4_fseek(&f, (int64_t)offset, SEEK_SET);
        if (rc != EOK) {
            ext4_fclose(&f);
            if (exclusive_create) {
                int cleanup = ext4_fremove(full);
                if (cleanup != EOK) return EXT_ENGINE_CLEANUP_FAILED;
            }
            return map_lw(rc);
        }
    }
    size_t wrote = 0;
    rc = ext4_fwrite(&f, buf, count, &wrote);
    int close_rc = ext4_fclose(&f);
    if (rc != EOK || close_rc != EOK || wrote != count) {
        if (exclusive_create) {
            int cleanup = ext4_fremove(full);
            if (cleanup != EOK) return EXT_ENGINE_CLEANUP_FAILED;
        }
        if (rc != EOK) return map_lw(rc);
        if (close_rc != EOK) return map_lw(close_rc);
        return -EIO;
    }
    *out_written = wrote;
    return 0;
}

int ext_engine_write_exclusive(uint64_t vol_handle, const char *path, uint64_t offset,
                               const void *buf, size_t count, bool create,
                               bool exclusive_create, size_t *out_written)
{
    pthread_mutex_lock(&g_ext_mu);
    int rc = ext_engine_write_exclusive_locked(vol_handle, path, offset, buf, count,
                                               create, exclusive_create, out_written);
    pthread_mutex_unlock(&g_ext_mu);
    return rc;
}

int ext_engine_write(uint64_t vol_handle, const char *path, uint64_t offset,
                     const void *buf, size_t count, bool create, size_t *out_written)
{
    pthread_mutex_lock(&g_ext_mu);
    int rc = ext_engine_write_exclusive_locked(vol_handle, path, offset, buf, count,
                                               create, false, out_written);
    pthread_mutex_unlock(&g_ext_mu);
    return rc;
}

static int ext_engine_mkdir_locked(uint64_t vol_handle, const char *path)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v || !v->mounted || !path) return -EINVAL;
	if (v->read_only) return -EROFS;
	close_ext_read_session_for(v);
	char full[EXT_PATH_MAX];
	int j = join_path(full, sizeof(full), v, path);
	if (j != 0) return j;
	return map_lw(ext4_dir_mk(full));
}

int ext_engine_mkdir(uint64_t vol_handle, const char *path)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_mkdir_locked(vol_handle, path);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_delete_locked(uint64_t vol_handle, const char *path)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v || !v->mounted || !path) return -EINVAL;
	if (v->read_only) return -EROFS;
	close_ext_read_session_for(v);
	char full[EXT_PATH_MAX];
	int j = join_path(full, sizeof(full), v, path);
	if (j != 0) return j;

	ext4_dir d;
	if (ext4_dir_open(&d, full) == EOK) {
		/* ext4_dir_entry_next() returns NULL on I/O error too: never
		 * mistake a failed scan for an empty directory. */
		v->io_error = false;
		const ext4_direntry *de;
		/* Match FAT: non-empty directory → ENOTEMPTY, never recurse. */
		while ((de = ext4_dir_entry_next(&d)) != NULL) {
			if (de->name[0] == '.' &&
			    (de->name_length == 1 ||
			     (de->name_length == 2 && de->name[1] == '.'))) {
				continue;
			}
			ext4_dir_close(&d);
			return -ENOTEMPTY;
		}
		if (v->io_error) {
			ext4_dir_close(&d);
			return -EIO;
		}
		ext4_dir_close(&d);
		return map_lw(ext4_dir_rm(full));
	}
	return map_lw(ext4_fremove(full));
}

int ext_engine_delete(uint64_t vol_handle, const char *path)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_delete_locked(vol_handle, path);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

static int ext_engine_rename_locked(uint64_t vol_handle, const char *from, const char *to)
{
	ExtVolumeContext *v = from_handle(vol_handle);
	if (!v || !v->mounted || !from || !to) return -EINVAL;
	if (v->read_only) return -EROFS;
	close_ext_read_session_for(v);
	char a[EXT_PATH_MAX], b[EXT_PATH_MAX];
	int j = join_path(a, sizeof(a), v, from);
	if (j != 0) return j;
	j = join_path(b, sizeof(b), v, to);
	if (j != 0) return j;
	int rc = ext4_frename(a, b);
	if (rc != EOK) rc = ext4_dir_mv(a, b);
	return map_lw(rc);
}

int ext_engine_rename(uint64_t vol_handle, const char *from, const char *to)
{
	pthread_mutex_lock(&g_ext_mu);
	int rc = ext_engine_rename_locked(vol_handle, from, to);
	pthread_mutex_unlock(&g_ext_mu);
	return rc;
}

int ext_engine_mkfs(uint64_t block_handle, const char *label)
{
	ExtVolumeContext *v = alloc_volume(block_handle, false);
	if (!v) return -EINVAL;
	if (label && strlen(label) > 15) {
		free_volume(v);
		return -ENAMETOOLONG;
	}

	pthread_mutex_lock(&g_ext_mu);
	pthread_mutex_lock(&g_ext_read_mu);
	close_ext_read_session_locked();
	pthread_mutex_unlock(&g_ext_read_mu);
	int rc = take_slot(v);
	if (rc != 0) {
		pthread_mutex_unlock(&g_ext_mu);
		free_volume(v);
		return rc;
	}
	rc = ext4_device_register(&v->bdev, v->dev_name);
	if (rc != EOK) {
		drop_slot(v);
		pthread_mutex_unlock(&g_ext_mu);
		free_volume(v);
		return map_lw(rc);
	}
	v->registered = true;

	struct ext4_fs fs;
	memset(&fs, 0, sizeof(fs));
	struct ext4_mkfs_info info;
	memset(&info, 0, sizeof(info));
	info.len = v->bdev.part_size;
	/* 4 KiB blocks on larger volumes keep mkfs group/bitmap walks short;
	 * smaller volumes keep the sector-aligned minimum. */
	info.block_size = v->bdev.part_size >= 512ULL * 1024 * 1024
		? 4096
		: (v->ops->sector_size >= 1024 ? v->ops->sector_size : 1024);
	info.journal = false; /* no journal → no FINCOM_RECOVER under lwext4 */
	info.label = (label && label[0]) ? label : "";

	rc = ext4_mkfs(&fs, &v->bdev, &info, F_SET_EXT4);
	ext4_device_unregister(v->dev_name);
	v->registered = false;
	drop_slot(v);
	pthread_mutex_unlock(&g_ext_mu);
	free_volume(v);
	if (rc != EOK) return map_lw(rc);
	/* Formatting is not complete until the metadata reaches the device. */
	if (usb_block_sync(block_handle) != 0) return -EIO;
	return 0;
}

int ext_engine_probe(uint64_t block_handle)
{
	UsbBlockOps ops_snapshot;
	UsbBlockOps *ops = usb_block_snapshot(block_handle, &ops_snapshot) == 0 ? &ops_snapshot : NULL;
	if (!ops || ops->sector_size < 512 || ops->sector_size > 4096) return -EINVAL;
	/* Overflow-safe minimum-size check: the superblock lives at byte 1024 and
	 * needs at least 0x3A bytes inside the superblock, i.e. >= 2048 bytes total. */
	uint64_t min_sectors = (2048 + (uint64_t)ops->sector_size - 1) / ops->sector_size;
	if (ops->sector_count < min_sectors) return 0;

	uint8_t sector[4096];
	/* Superblock at byte 1024. */
	uint64_t lba = 1024 / ops->sector_size;
	uint32_t off = 1024 % ops->sector_size;
	if (usb_block_read(block_handle, lba, sector, 1) != 0) return -EIO;
	uint32_t magic_off = off + 0x38;
	uint16_t magic;
	if (magic_off + 2 > ops->sector_size) {
		/* Rare: magic straddles the sector boundary; read the next sector. */
		uint8_t next[4096];
		if (usb_block_read(block_handle, lba + 1, next, 1) != 0) return -EIO;
		if (magic_off + 1 == ops->sector_size) {
			/* Low magic byte is the last byte of the current sector. */
			magic = (uint16_t)sector[magic_off] | ((uint16_t)next[0] << 8);
		} else {
			uint32_t next_off = magic_off - ops->sector_size;
			magic = (uint16_t)next[next_off] | ((uint16_t)next[next_off + 1] << 8);
		}
	} else {
		magic = (uint16_t)sector[magic_off] | ((uint16_t)sector[magic_off + 1] << 8);
	}
	return magic == 0xEF53 ? 1 : 0;
}
