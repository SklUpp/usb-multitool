/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * f3 bridge implementation. See f3_bridge.h.
 *
 * f3 only forward-declares struct device, so the ABI-compatible definition is
 * repeated here. libdevs.c has the same layout; probe_device() receives a lazy
 * wrapper that saves original blocks only as f3 actually writes them.
 */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include "f3_bridge.h"

#include <errno.h>
#include <fcntl.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "libdevs.h"
#include "libflow.h"
#include "libprobe.h"
#include "libutils.h"
#include "usb_block.h"

/* Must match libdevs.c. */
struct device {
	uint64_t size_byte;
	unsigned int block_order;
	int (*read_blocks)(struct device *dev, char *buf,
		uint64_t first_pos, uint64_t last_pos);
	int (*write_blocks)(struct device *dev, const char *buf,
		uint64_t first_pos, uint64_t last_pos);
	int (*reset)(struct device *dev);
	void (*free)(struct device *dev);
	const char *(*get_filename)(struct device *dev);
};

#define F3_PROGRESS_STEP_BYTES (1024ULL * 1024ULL)
#define F3_IO_CHUNK_BYTES (1024ULL * 1024ULL)
#define F3_SAVED_EMPTY UINT64_MAX
#define F3_SAVED_ZERO UINT64_MAX
#define F3_SAVED_SPILL_TAG 1ULL
#define F3_SAVED_INITIAL_CAP 1024u
#define F3_SAVED_SLAB_BYTES (1024ULL * 1024ULL)

struct f3_saved_slab {
	uint8_t *data;
	size_t used;
	size_t cap;
};

struct f3_saved_store {
	uint64_t *keys;
	uint64_t *values;
	size_t cap;
	size_t count;
	struct f3_saved_slab *slabs;
	size_t slab_count;
	size_t slab_cap;
	uint64_t ram_bytes;
	uint64_t spill_used;
	int spill_fd;
	const char *cache_dir;
	uint32_t block_size;
};

struct f3_usb_dev;

struct f3_lazy_dev {
	struct device dev;
	struct f3_usb_dev *u;
	struct f3_saved_store store;
};

struct f3_usb_dev {
	/* Must be first: f3's free_device() frees this pointer. */
	struct device dev;

	uint64_t handle;
	uint32_t sector_size;
	uint64_t sector_count;
	const struct f3_probe_callbacks *cb;

	uint64_t bytes_done;
	uint64_t bytes_total;
	uint64_t next_progress;

	int phase; /* 0 = probe, 1 = restore */
	int cancelled;
	int probe_io_error;
	int recover_error;
	int saved_oom;

	struct f3_lazy_dev lazy;
};

static void report_progress(struct f3_usb_dev *u)
{
	if (!u->cb || !u->cb->progress || u->bytes_done < u->next_progress)
		return;
	u->next_progress = u->bytes_done + F3_PROGRESS_STEP_BYTES;
	u->cb->progress(u->cb->progress_ctx,
		u->bytes_done < u->bytes_total ? u->bytes_done : u->bytes_total,
		u->bytes_total);
}

static int probe_cancelled(struct f3_usb_dev *u)
{
	/* Restoring saved blocks must never be aborted by a late cancel. */
	if (u->phase != 0 || !u->cb || !u->cb->cancelled)
		return 0;
	if (!u->cb->cancelled(u->cb->cancel_ctx))
		return 0;
	u->cancelled = 1;
	return 1;
}

static int f3_io(struct f3_usb_dev *u, int writing, char *buf,
		uint64_t first_pos, uint64_t last_pos)
{
	const uint64_t block_order = u->dev.block_order;
	const uint64_t block_size = 1ULL << block_order;
	uint64_t blocks, bytes, lba, sectors, done;
	uint64_t max_sectors;

	if (last_pos < first_pos)
		return 0;
	blocks = last_pos - first_pos + 1;
	if (blocks > (UINT64_MAX >> block_order))
		return -EOVERFLOW;
	bytes = blocks << block_order;
	if (bytes / block_size != blocks)
		return -EOVERFLOW;
	lba = (first_pos << block_order) / u->sector_size;
	sectors = bytes / u->sector_size;
	max_sectors = F3_IO_CHUNK_BYTES / u->sector_size;
	if (max_sectors == 0)
		max_sectors = 1;

	for (done = 0; done < sectors; ) {
		uint64_t chunk = sectors - done;
		int rc;

		if (probe_cancelled(u))
			return -ECANCELED;
		if (chunk > max_sectors)
			chunk = max_sectors;
		if (writing) {
			rc = usb_block_write(u->handle, lba + done,
				(const char *)buf + done * u->sector_size,
				(uint32_t)chunk);
		} else {
			rc = usb_block_read(u->handle, lba + done,
				buf + done * u->sector_size,
				(uint32_t)chunk);
		}
		if (rc != 0) {
			if (u->phase == 0)
				u->probe_io_error = rc;
			else
				u->recover_error = rc;
			return rc;
		}
		done += chunk;
		u->bytes_done += chunk * u->sector_size;
		report_progress(u);
	}
	return 0;
}

static int f3_read_blocks(struct device *dev, char *buf,
		uint64_t first_pos, uint64_t last_pos)
{
	return f3_io((struct f3_usb_dev *)dev, 0, buf, first_pos, last_pos);
}

static int f3_write_blocks(struct device *dev, const char *buf,
		uint64_t first_pos, uint64_t last_pos)
{
	return f3_io((struct f3_usb_dev *)dev, 1, (char *)buf, first_pos,
		last_pos);
}

static int f3_reset(struct device *dev)
{
	struct f3_usb_dev *u = (struct f3_usb_dev *)dev;

	if (!u->cb || !u->cb->reset)
		return 0;
	return u->cb->reset(u->cb->reset_ctx) ? -EIO : 0;
}

static const char *f3_get_filename(struct device *dev)
{
	(void)dev;
	return "usb-block";
}

static size_t f3_saved_hash(uint64_t pos, size_t cap)
{
	pos ^= pos >> 33;
	pos *= 0xff51afd7ed558ccdULL;
	pos ^= pos >> 33;
	return (size_t)pos & (cap - 1);
}

static int f3_saved_find(struct f3_saved_store *s, uint64_t pos,
		uint64_t *slot)
{
	size_t i;

	if (s->cap == 0)
		return 0;
	for (i = f3_saved_hash(pos, s->cap);; i = (i + 1) & (s->cap - 1)) {
		if (s->keys[i] == F3_SAVED_EMPTY)
			return 0;
		if (s->keys[i] == pos) {
			*slot = s->values[i];
			return 1;
		}
	}
}

static int f3_saved_grow(struct f3_saved_store *s)
{
	size_t newcap = s->cap ? s->cap * 2 : F3_SAVED_INITIAL_CAP;
	uint64_t *keys;
	uint64_t *values;
	size_t i;

	if (newcap < s->cap)
		return -ENOMEM;
	keys = (uint64_t *)malloc(newcap * sizeof(*keys));
	values = (uint64_t *)calloc(newcap, sizeof(*values));
	if (!keys || !values) {
		free(keys);
		free(values);
		return -ENOMEM;
	}
	memset(keys, 0xFF, newcap * sizeof(*keys));
	for (i = 0; i < s->cap; i++) {
		size_t j;

		if (s->keys[i] == F3_SAVED_EMPTY)
			continue;
		j = f3_saved_hash(s->keys[i], newcap);
		while (keys[j] != F3_SAVED_EMPTY)
			j = (j + 1) & (newcap - 1);
		keys[j] = s->keys[i];
		values[j] = s->values[i];
	}
	free(s->keys);
	free(s->values);
	s->keys = keys;
	s->values = values;
	s->cap = newcap;
	return 0;
}

static uint64_t f3_saved_ram_slot(uint8_t *p)
{
	return (uint64_t)(uintptr_t)p;
}

static uint64_t f3_saved_spill_slot(uint64_t offset)
{
	return (offset << 1) | F3_SAVED_SPILL_TAG;
}

static int f3_saved_is_spill(uint64_t slot)
{
	return (slot & F3_SAVED_SPILL_TAG) != 0;
}

static uint64_t f3_saved_spill_offset(uint64_t slot)
{
	return slot >> 1;
}

static int f3_spill_open(struct f3_saved_store *s)
{
	const char *dirs[4];
	char path[512];
	int fd = -1;
	size_t i;

	dirs[0] = s->cache_dir;
	dirs[1] = getenv("TMPDIR");
	dirs[2] = "/data/local/tmp";
	dirs[3] = "/tmp";
	for (i = 0; i < sizeof(dirs) / sizeof(dirs[0]) && fd < 0; i++) {
		int n;

		if (!dirs[i] || !*dirs[i])
			continue;
		n = snprintf(path, sizeof(path), "%s/f3save_XXXXXX", dirs[i]);
		if (n < 0 || (size_t)n >= sizeof(path))
			continue;
		fd = mkstemp(path);
		if (fd >= 0) {
			(void)unlink(path); /* fd-only; kernel reclaims on close/crash */
			break;
		}
	}
	if (fd < 0)
		return -ENOMEM;
	s->spill_fd = fd;
	return 0;
}

static int f3_spill_write(struct f3_saved_store *s, const uint8_t *data,
		size_t size, uint64_t offset)
{
	size_t done = 0;

	if (s->spill_fd < 0) {
		int rc = f3_spill_open(s);

		if (rc != 0)
			return rc;
	}
	while (done < size) {
		ssize_t n = pwrite(s->spill_fd, data + done, size - done,
				   (off_t)(offset + done));

		if (n < 0) {
			if (errno == EINTR) continue;
			return -errno;
		}
		if (n == 0)
			return -EIO;
		done += (size_t)n;
	}
	return 0;
}

static int f3_spill_read(struct f3_saved_store *s, uint8_t *data, size_t size,
		uint64_t offset)
{
	size_t done = 0;

	while (done < size) {
		ssize_t n = pread(s->spill_fd, data + done, size - done,
				  (off_t)(offset + done));

		if (n < 0) {
			if (errno == EINTR) continue;
			return -errno;
		}
		if (n == 0)
			return -EIO;
		done += (size_t)n;
	}
	return 0;
}

static uint8_t *f3_saved_alloc(struct f3_saved_store *s, size_t size)
{
	struct f3_saved_slab *slab;
	uint8_t *p;

	if (size == 0 || size > F3_PROBE_MAX_SAVED_BYTES ||
			s->spill_used > F3_PROBE_MAX_SAVED_BYTES - size ||
			s->ram_bytes > F3_PROBE_MAX_SAVED_BYTES - size - s->spill_used ||
			s->ram_bytes > F3_RAM_SAVED_BYTES ||
			size > F3_RAM_SAVED_BYTES - s->ram_bytes)
		return NULL;
	if (s->slab_count == 0 ||
			s->slabs[s->slab_count - 1].cap -
				s->slabs[s->slab_count - 1].used < size) {
		size_t cap = size > F3_SAVED_SLAB_BYTES ? size : F3_SAVED_SLAB_BYTES;

		if (s->slab_count == s->slab_cap) {
			size_t newcap = s->slab_cap ? s->slab_cap * 2 : 8;
			struct f3_saved_slab *slabs = (struct f3_saved_slab *)
				realloc(s->slabs, newcap * sizeof(*slabs));

			if (!slabs)
				return NULL;
			s->slabs = slabs;
			s->slab_cap = newcap;
		}
		slab = &s->slabs[s->slab_count];
		slab->data = (uint8_t *)malloc(cap);
		if (!slab->data)
			return NULL;
		slab->used = 0;
		slab->cap = cap;
		s->slab_count++;
	}
	slab = &s->slabs[s->slab_count - 1];
	p = slab->data + slab->used;
	slab->used += size;
	s->ram_bytes += size;
	return p;
}

static int f3_saved_insert(struct f3_saved_store *s, uint64_t pos, uint64_t slot)
{
	size_t i;

	if (s->cap == 0 || s->count + 1 > s->cap - s->cap / 4) {
		int rc = f3_saved_grow(s);

		if (rc != 0)
			return rc;
	}
	i = f3_saved_hash(pos, s->cap);
	while (s->keys[i] != F3_SAVED_EMPTY)
		i = (i + 1) & (s->cap - 1);
	s->keys[i] = pos;
	s->values[i] = slot;
	s->count++;
	return 0;
}

static void f3_saved_free(struct f3_saved_store *s)
{
	size_t i;

	if (s->spill_fd >= 0)
		close(s->spill_fd);
	for (i = 0; i < s->slab_count; i++)
		free(s->slabs[i].data);
	free(s->slabs);
	free(s->keys);
	free(s->values);
	memset(s, 0, sizeof(*s));
	s->spill_fd = -1;
}

static int f3_lazy_save_block(struct f3_lazy_dev *l, uint64_t pos)
{
	struct f3_usb_dev *u = l->u;
	struct f3_saved_store *s = &l->store;
	uint8_t tmp[4096];
	uint8_t *dst;
	uint64_t slot;
	int rc;
	size_t i;

	if (f3_saved_find(s, pos, &slot))
		return 0;
	if (s->block_size == 0 || s->block_size > sizeof(tmp))
		return -EINVAL;
	rc = u->dev.read_blocks(&u->dev, (char *)tmp, pos, pos);
	if (rc != 0)
		return rc;
	for (i = 0; i < s->block_size; i++) {
		if (tmp[i] != 0)
			break;
	}
	if (i == s->block_size)
		return f3_saved_insert(s, pos, F3_SAVED_ZERO);
	dst = f3_saved_alloc(s, s->block_size);
	if (dst) {
		memcpy(dst, tmp, s->block_size);
		return f3_saved_insert(s, pos, f3_saved_ram_slot(dst));
	}
	if (s->ram_bytes + s->spill_used >
			F3_PROBE_MAX_SAVED_BYTES - s->block_size)
		return -ENOMEM;
	if (s->spill_fd < 0) {
		rc = f3_spill_open(s);
		if (rc != 0)
			return rc;
	}
	slot = s->spill_used;
	rc = f3_spill_write(s, tmp, s->block_size, slot);
	if (rc != 0)
		return rc;
	s->spill_used += s->block_size;
	return f3_saved_insert(s, pos, f3_saved_spill_slot(slot));
}

static int f3_lazy_read_blocks(struct device *dev, char *buf,
		uint64_t first_pos, uint64_t last_pos)
{
	struct f3_lazy_dev *l = (struct f3_lazy_dev *)dev;

	return l->u->dev.read_blocks(&l->u->dev, buf, first_pos, last_pos);
}

static int f3_lazy_write_blocks(struct device *dev, const char *buf,
		uint64_t first_pos, uint64_t last_pos)
{
	struct f3_lazy_dev *l = (struct f3_lazy_dev *)dev;
	struct f3_usb_dev *u = l->u;
	uint64_t pos;

	if (last_pos < first_pos)
		return 0;
	for (pos = first_pos;; pos++) {
		int rc = f3_lazy_save_block(l, pos);

		if (rc != 0) {
			if (rc == -ENOMEM)
				u->saved_oom = 1;
			if (u->probe_io_error == 0)
				u->probe_io_error = rc;
			return rc;
		}
		if (pos == last_pos)
			break;
	}
	return u->dev.write_blocks(&u->dev, buf, first_pos, last_pos);
}

static int f3_lazy_reset(struct device *dev)
{
	struct f3_lazy_dev *l = (struct f3_lazy_dev *)dev;

	return l->u->dev.reset ? l->u->dev.reset(&l->u->dev) : 0;
}

static const char *f3_lazy_get_filename(struct device *dev)
{
	(void)dev;
	return "usb-block";
}

static void f3_restore_saved(struct f3_usb_dev *u)
{
	struct f3_saved_store *s = &u->lazy.store;
	uint8_t zero[4096] = {0};
	uint8_t tmp[4096];
	size_t i;

	for (i = 0; i < s->cap; i++) {
		const char *data;
		uint64_t slot;

		if (s->keys[i] == F3_SAVED_EMPTY)
			continue;
		slot = s->values[i];
		if (slot == F3_SAVED_ZERO) {
			data = (const char *)zero;
		} else if (f3_saved_is_spill(slot)) {
			if (f3_spill_read(s, tmp, s->block_size,
					f3_saved_spill_offset(slot)) != 0) {
				u->recover_error = -EIO;
				continue;
			}
			data = (const char *)tmp;
		} else {
			data = (const char *)(uintptr_t)slot;
		}
		if (u->dev.write_blocks(&u->dev, data, s->keys[i],
				s->keys[i]) != 0)
			u->recover_error = -EIO;
	}
}

int f3_probe_run(uint64_t block_handle, uint64_t sector_size,
		uint64_t sector_count,
		const struct f3_probe_callbacks *callbacks,
		const char *cache_dir,
		struct f3_probe_result *out)
{
	static const struct f3_probe_callbacks empty_callbacks = {0};
	struct f3_usb_dev *u;
	struct probe_results results;
	uint64_t size, block_size;
	uint64_t real_size, cache_size;
	int probe_rc, cancelled, probe_io_error, restored_ok, sync_rc;
	int saved_oom;
	unsigned int order;

	if (!out)
		return -EINVAL;
	memset(out, 0, sizeof(*out));
	out->status = F3_PROBE_ERR_GEOMETRY;

	if (!callbacks)
		callbacks = &empty_callbacks;
	if (sector_size < 512 || sector_size > 4096 ||
			(sector_size & (sector_size - 1)) != 0)
		return out->status;
	if (sector_count == 0 || sector_count > UINT64_MAX / sector_size)
		return out->status;
	size = sector_count * sector_size;
	/* f3 asserts left_pos < mid_drive_pos; 2 MiB is its smallest unit test. */
	if (size < 2ULL * MEGABYTE_SIZE)
		return out->status;

	order = ilog2(sector_size);
	block_size = 1ULL << order;

	u = (struct f3_usb_dev *)calloc(1, sizeof(*u));
	if (!u) {
		out->status = F3_PROBE_ERR_OOM;
		return out->status;
	}
	u->handle = block_handle;
	u->sector_size = (uint32_t)sector_size;
	u->sector_count = sector_count;
	u->cb = callbacks;
	u->bytes_total = size;

	u->dev.size_byte = size;
	u->dev.block_order = order;
	u->dev.read_blocks = f3_read_blocks;
	u->dev.write_blocks = f3_write_blocks;
	u->dev.reset = f3_reset;
	u->dev.free = NULL;
	u->dev.get_filename = f3_get_filename;

	u->lazy.u = u;
	u->lazy.dev.size_byte = size;
	u->lazy.dev.block_order = order;
	u->lazy.dev.read_blocks = f3_lazy_read_blocks;
	u->lazy.dev.write_blocks = f3_lazy_write_blocks;
	u->lazy.dev.reset = f3_lazy_reset;
	u->lazy.dev.free = NULL;
	u->lazy.dev.get_filename = f3_lazy_get_filename;
	u->lazy.store.block_size = (uint32_t)block_size;
	u->lazy.store.spill_fd = -1;
	u->lazy.store.cache_dir = cache_dir;

	memset(&results, 0, sizeof(results));
	probe_rc = probe_device(&u->lazy.dev, &results, dummy_cb, 0, 0, 0);

	/* Always restore what was written, even after cancel or I/O error. */
	u->phase = 1;
	f3_restore_saved(u);
	sync_rc = usb_block_sync(u->handle);
	restored_ok = (u->recover_error == 0 && sync_rc == 0);

	cancelled = u->cancelled;
	probe_io_error = u->probe_io_error;
	saved_oom = u->saved_oom;
	real_size = results.real_size_byte;
	cache_size = 0;
	if (results.block_order < 64 &&
			results.cache_size_block <=
				(UINT64_MAX >> results.block_order))
		cache_size = results.cache_size_block << results.block_order;
	out->announced_size_byte = size;
	out->real_size_byte = real_size;
	out->cache_size_byte = cache_size;
	out->wrap = results.wrap;
	out->block_order = results.block_order ? results.block_order : order;
	out->restored_ok = restored_ok;

	f3_saved_free(&u->lazy.store);
	free(u);

	if (cancelled) {
		out->status = F3_PROBE_ERR_CANCELLED;
		return out->status;
	}
	if (probe_rc != 0 && probe_io_error == 0)
		probe_io_error = probe_rc;
	if (saved_oom) {
		out->status = F3_PROBE_ERR_OOM;
		return out->status;
	}
	if (probe_io_error != 0) {
		out->status = probe_io_error;
		return out->status;
	}
	if (!dev_param_valid(real_size, size, results.wrap, out->block_order)) {
		out->status = F3_PROBE_ERR_GEOMETRY;
		return out->status;
	}
	out->status = F3_PROBE_OK;
	out->fake_type = (int)dev_param_to_type(real_size, size, results.wrap,
		out->block_order);
	return out->status;
}
