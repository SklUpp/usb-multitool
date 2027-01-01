/* Host regression: sequential FAT chunks must stay in one open FIL and clean up
 * through sync/delete/unmount. The image is 64 MiB so FAT32 mkfs is valid. */
#include "fat_engine.h"
#include "ff.h"
#include "usb_block.h"

#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SECTOR_SIZE 512u
#define SECTOR_COUNT 131072u
#define FILE_SIZE (4u * 1024u * 1024u)
#define CHUNK_SIZE (64u * 1024u)

static uint8_t *g_image;
static int g_fail_write_at = -1;
static int g_fail_sync_at = -1;
static int g_sync_count = 0;
/* One-shot read injection: fail the first read covering this LBA. */
static int64_t g_fail_read_lba = -1;
static int g_injected_read_failures = 0;

typedef struct {
	uint64_t done;
	uint64_t total;
	int progress_calls;
	int cancel_calls;
	int cancel_at;
	uint64_t vol;
	int reenter;
	int reentry_rc;
} AllocProbe;

static void alloc_progress(void *ctx, uint64_t done, uint64_t total)
{
	AllocProbe *p = (AllocProbe *)ctx;

	p->done = done;
	p->total = total;
	p->progress_calls++;
	if (p->reenter && p->reentry_rc == 0) {
		FatStat st;

		p->reentry_rc = fat_engine_stat(p->vol, "/reentry.bin", &st);
	}
}

static int alloc_cancel(void *ctx)
{
	AllocProbe *p = (AllocProbe *)ctx;

	p->cancel_calls++;
	return p->cancel_at > 0 && p->cancel_calls >= p->cancel_at;
}

static int cancel_second_call(void *ctx)
{
	int *calls = (int *)ctx;

	(*calls)++;
	return *calls >= 2;
}

static void arm_cleanup_write_failure(void *ctx, uint64_t done, uint64_t total)
{
	(void)ctx;
	(void)total;
	/* Runs after the first chunk's write but before the cancel check. */
	if (done == CHUNK_SIZE) g_fail_write_at = 0;
}

static int img_read(void *ctx, uint64_t lba, void *buf, uint32_t sectors)
{
	(void)ctx;
	if (g_fail_read_lba >= 0 && (uint64_t)g_fail_read_lba >= lba &&
	    (uint64_t)g_fail_read_lba < lba + sectors) {
		g_fail_read_lba = -1;
		g_injected_read_failures++;
		return -1;
	}
	if (lba + sectors > SECTOR_COUNT) return -1;
	memcpy(buf, g_image + lba * SECTOR_SIZE, (size_t)sectors * SECTOR_SIZE);
	return 0;
}

static int img_write(void *ctx, uint64_t lba, const void *buf, uint32_t sectors)
{
	(void)ctx;
	if (g_fail_write_at == 0) {
		g_fail_write_at = -1;
		return -1;
	}
	if (g_fail_write_at > 0) g_fail_write_at--;
	if (lba + sectors > SECTOR_COUNT) return -1;
	memcpy(g_image + lba * SECTOR_SIZE, buf, (size_t)sectors * SECTOR_SIZE);
	return 0;
}

static int img_sync(void *ctx)
{
	(void)ctx;
	if (g_fail_sync_at == 0) {
		g_fail_sync_at = -1;
		return -1;
	}
	if (g_fail_sync_at > 0) g_fail_sync_at--;
	g_sync_count++;
	return 0;
}

static int fail(const char *what, int rc)
{
	fprintf(stderr, "FAIL %s rc=%d\n", what, rc);
	return 1;
}

static int write_chunks(uint64_t vol, const char *path, const uint8_t *chunk, size_t total)
{
	uint64_t offset = 0;
	while (offset < total) {
		size_t part = total - offset < CHUNK_SIZE ? total - offset : CHUNK_SIZE;
		size_t written = 0;
		int rc = fat_engine_write_file(vol, path, offset, chunk, part, &written, total,
					       offset == 0 ? 2 : 0);
		if (rc != 0) return rc;
		if (written != part) return FAT_ENGINE_CLEANUP_FAILED;
		offset += part;
	}
	return 0;
}

static int check_tail(uint64_t vol, const char *path, const uint8_t *chunk)
{
	uint8_t readback[CHUNK_SIZE];
	size_t read = 0;
	int rc = fat_engine_read_file(vol, path, FILE_SIZE - CHUNK_SIZE, readback,
				      sizeof(readback), &read);
	if (rc != 0) return rc;
	if (read != sizeof(readback) || memcmp(readback, chunk, sizeof(readback)) != 0) {
		return FAT_ENGINE_CLEANUP_FAILED;
	}
	return 0;
}

static uint16_t rd_le16(const uint8_t *p)
{
	return (uint16_t)p[0] | (uint16_t)((uint16_t)p[1] << 8);
}

static uint32_t rd_le32(const uint8_t *p)
{
	return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) |
	       ((uint32_t)p[3] << 24);
}

/* Cluster size from the FAT32 BPB at sector 0 of the in-memory image. */
static uint32_t frag_cluster_bytes(void)
{
	uint16_t bps = rd_le16(g_image + 11);
	uint32_t spc = g_image[13];

	if (bps == 0 || spc == 0 || (spc & (spc - 1)) != 0) return 0;
	return (uint32_t)bps * spc;
}

/*
 * Build /frag.dat with one cluster per fragment: a spacer file takes the
 * next free cluster after every target chunk, so the allocator cannot keep
 * the target contiguous. With >511 fragments CREATE_LINKMAP outgrows the
 * initial 1024-entry CLMT in fat_engine_format_file_as_ext4.
 */
static int create_fragmented_file(uint64_t vol, uint32_t cluster_bytes, int fragments)
{
	uint8_t *buf = (uint8_t *)malloc(cluster_bytes);
	uint64_t total = (uint64_t)fragments * cluster_bytes;
	int rc = 0;

	if (!buf) return -1;
	memset(buf, 0x5A, cluster_bytes);
	for (int i = 0; i < fragments && rc == 0; i++) {
		size_t written = 0;

		rc = fat_engine_write_file(vol, "/frag.dat", (uint64_t)i * cluster_bytes,
					   buf, cluster_bytes, &written, total,
					   i == 0 ? 2 : 0);
		if (rc != 0 || written != cluster_bytes) break;
		if (i + 1 < fragments) {
			char spacer[32];
			int n = snprintf(spacer, sizeof(spacer), "/sp%04d.bin", i);

			written = 0;
			if (n < 0 || (size_t)n >= sizeof(spacer)) {
				rc = -1;
				break;
			}
			rc = fat_engine_write_file(vol, spacer, 0, buf, 1, &written,
						   1, 2);
			if (rc != 0 || written != 1) break;
		}
	}
	free(buf);
	return rc;
}

/*
 * Walk /frag.dat's on-disk FAT chain straight from g_image and report the
 * fragment count (same definition ff.c uses), the cluster count, the file
 * size, and the FAT sector holding the ~300th cluster's entry, so a test
 * can fail exactly the read CREATE_LINKMAP needs mid-walk.
 */
static int frag_chain_info(int *out_fragments, uint64_t *out_clusters,
			   uint64_t *out_size, uint64_t *out_mid_fat_lba)
{
	uint16_t bps = rd_le16(g_image + 11);
	uint32_t spc = g_image[13];
	uint32_t reserved = rd_le16(g_image + 14);
	uint32_t nfats = g_image[16];
	uint32_t fatsz = rd_le32(g_image + 36);
	uint32_t root_cluster = rd_le32(g_image + 44);
	uint64_t fat_base = (uint64_t)reserved * bps;
	uint64_t data_base_lba = (uint64_t)reserved + (uint64_t)nfats * fatsz;
	uint32_t first_cluster = 0;
	uint32_t file_size = 0;
	uint32_t dir_cluster = root_cluster;
	int found = 0;

	if (bps == 0 || spc == 0 || fatsz == 0 || root_cluster < 2) return -1;
	for (int guard = 0; guard < 4096 && !found && dir_cluster >= 2 &&
	     dir_cluster < 0x0FFFFFF8u; guard++) {
		uint64_t dir_off = (data_base_lba + (uint64_t)(dir_cluster - 2) * spc) *
				   bps;
		uint32_t entries = (uint32_t)bps * spc / 32u;

		for (uint32_t i = 0; i < entries; i++) {
			const uint8_t *e = g_image + dir_off + (uint64_t)i * 32u;

			if (e[0] == 0x00) break;
			if (e[0] == 0xE5 || (e[11] & 0x0F) == 0x0F) continue;
			if (memcmp(e, "FRAG    DAT", 11) == 0) {
				first_cluster = ((uint32_t)rd_le16(e + 20) << 16) |
						rd_le16(e + 26);
				file_size = rd_le32(e + 28);
				found = 1;
				break;
			}
		}
		if (!found)
			dir_cluster = rd_le32(g_image + fat_base +
					      (uint64_t)dir_cluster * 4u) &
					0x0FFFFFFFu;
	}
	if (!found || first_cluster < 2) return -1;

	{
		int fragments = 0;
		uint64_t clusters = 0;
		uint64_t mid_fat_lba = 0;
		uint32_t prev = 0;
		uint32_t cl = first_cluster;

		while (cl >= 2 && cl < 0x0FFFFFF8u) {
			uint32_t next;

			if (clusters == 0 || cl != prev + 1) fragments++;
			clusters++;
			if (clusters == 300)
				mid_fat_lba = (uint64_t)reserved + ((uint64_t)cl * 4u) / bps;
			next = rd_le32(g_image + fat_base + (uint64_t)cl * 4u) &
			       0x0FFFFFFFu;
			if (next == cl || clusters > 1000000u) return -1;
			prev = cl;
			cl = next;
		}
		if (mid_fat_lba == 0) return -1;
		*out_fragments = fragments;
		*out_clusters = clusters;
		*out_size = file_size;
		*out_mid_fat_lba = mid_fat_lba;
	}
	return 0;
}

int main(void)
{
	UsbBlockOps ops = {
		.read = img_read,
		.write = img_write,
		.sync = img_sync,
		.ctx = NULL,
		.sector_size = SECTOR_SIZE,
		.sector_count = SECTOR_COUNT,
	};
	uint8_t chunk[CHUNK_SIZE];
	uint64_t vol = 0;
	uint64_t block = 0;
	FatFsKind kind = FAT_KIND_UNKNOWN;
	FatStat st;
	size_t written = 0;
	int rc;

	g_image = calloc(SECTOR_COUNT, SECTOR_SIZE);
	if (!g_image) return fail("alloc", 0);
	for (size_t i = 0; i < sizeof(chunk); i++) chunk[i] = (uint8_t)(i * 31u);

	block = usb_block_register(&ops);
	rc = fat_engine_mkfs(block, SECTOR_SIZE, SECTOR_COUNT, FAT_MKFS_FAT32, 0);
	if (rc != 0) return fail("mkfs", rc);
	rc = fat_engine_mount(block, SECTOR_SIZE, SECTOR_COUNT, &kind, &vol);
	if (rc != 0) return fail("mount", rc);
	if (kind != FAT_KIND_FAT32) return fail("kind", kind);

	rc = write_chunks(vol, "/stream.bin", chunk, FILE_SIZE);
	if (rc != 0) return fail("chunks", rc);
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("sync", rc);
	rc = fat_engine_stat(vol, "/stream.bin", &st);
	if (rc != 0) return fail("stat", rc);
	if (st.size != FILE_SIZE) return fail("size", (int)st.size);
	rc = check_tail(vol, "/stream.bin", chunk);
	if (rc != 0) return fail("tail", rc);

	/* The read session must seek backwards, then continue sequentially without reopening. */
	{
		uint8_t readback[CHUNK_SIZE];
		size_t read = 0;
		rc = fat_engine_read_file(vol, "/stream.bin", 0, readback, sizeof(readback), &read);
		if (rc != 0 || read != sizeof(readback) ||
		    memcmp(readback, chunk, sizeof(readback)) != 0) {
			return fail("read session rewind", rc);
		}
		read = 0;
		rc = fat_engine_read_file(vol, "/stream.bin", CHUNK_SIZE, readback,
					  sizeof(readback), &read);
		if (rc != 0 || read != sizeof(readback) ||
		    memcmp(readback, chunk, sizeof(readback)) != 0) {
			return fail("read session sequential", rc);
		}
		read = 0;
		rc = fat_engine_read_file(vol, "/stream.bin", 0, readback, sizeof(readback), &read);
		if (rc != 0 || read != sizeof(readback) ||
		    memcmp(readback, chunk, sizeof(readback)) != 0) {
			return fail("read session rewind again", rc);
		}
	}

	/* Read/stat/list must see a just-written file without an explicit sync. */
	{
		FatDirEnt entries[16];
		size_t count = 0;
		size_t read = 0;
		uint8_t readback[CHUNK_SIZE];
		rc = fat_engine_write_file(vol, "/readnow.bin", 0, chunk, CHUNK_SIZE,
					   &written, CHUNK_SIZE, 2);
		if (rc != 0) return fail("readnow create", rc);
		rc = fat_engine_read_file(vol, "/readnow.bin", 0, readback,
					  sizeof(readback), &read);
		if (rc != 0 || read != sizeof(readback) ||
		    memcmp(readback, chunk, sizeof(readback)) != 0) {
			return fail("readnow read", rc);
		}
		rc = fat_engine_write_file(vol, "/statnow.bin", 0, chunk, CHUNK_SIZE,
					   &written, CHUNK_SIZE, 2);
		if (rc != 0) return fail("statnow create", rc);
		rc = fat_engine_stat(vol, "/statnow.bin", &st);
		if (rc != 0 || st.size != CHUNK_SIZE) return fail("statnow size", rc);
		rc = fat_engine_write_file(vol, "/listnow.bin", 0, chunk, CHUNK_SIZE,
					   &written, CHUNK_SIZE, 2);
		if (rc != 0) return fail("listnow create", rc);
		rc = fat_engine_list(vol, "/", entries, 16, &count);
		if (rc != 0) return fail("listnow list", rc);
		int found = 0;
		for (size_t i = 0; i < count && i < 16; i++) {
			if (strcmp(entries[i].name, "listnow.bin") == 0) {
				found = entries[i].size == CHUNK_SIZE;
				break;
			}
		}
		if (!found) return fail("listnow size", 0);
		rc = fat_engine_delete(vol, "/readnow.bin");
		if (rc == 0) rc = fat_engine_delete(vol, "/statnow.bin");
		if (rc == 0) rc = fat_engine_delete(vol, "/listnow.bin");
		if (rc != 0) return fail("readnow cleanup", rc);
	}

	/* A structure-changing op must close the stream before touching the file. */
	rc = fat_engine_write_file(vol, "/open.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE, 2);
	if (rc != 0) return fail("open create", rc);
	rc = fat_engine_delete(vol, "/open.bin");
	if (rc != 0) return fail("delete open", rc);
	rc = fat_engine_stat(vol, "/open.bin", &st);
	if (rc == 0) return fail("deleted still present", 0);

	/* sync mid-file closes; the next chunk reopens at the exact offset. */
	rc = fat_engine_write_file(vol, "/mid.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE * 2, 2);
	if (rc != 0) return fail("mid create", rc);
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("mid sync", rc);
	rc = fat_engine_write_file(vol, "/mid.bin", CHUNK_SIZE, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE * 2, 0);
	if (rc != 0) return fail("mid append", rc);
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("mid append sync", rc);
	rc = fat_engine_stat(vol, "/mid.bin", &st);
	if (rc != 0 || st.size != CHUNK_SIZE * 2) return fail("mid size", rc);

	/* A failed chunk aborts the open FIL and removes an exclusive-created file. */
	rc = fat_engine_write_file(vol, "/fail.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE * 2, 2);
	if (rc != 0) return fail("fail create", rc);
	g_fail_write_at = 0;
	rc = fat_engine_write_file(vol, "/fail.bin", CHUNK_SIZE, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE * 2, 0);
	if (rc == 0) return fail("fail chunk accepted", 0);
	rc = fat_engine_stat(vol, "/fail.bin", &st);
	if (rc == 0) return fail("failed file still present", 0);
	rc = write_chunks(vol, "/recover.bin", chunk, CHUNK_SIZE);
	if (rc != 0) return fail("recover", rc);
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("recover sync", rc);

	/* A failed f_close must keep the session so the next sync retries it. */
	rc = fat_engine_write_file(vol, "/closefail.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE, 2);
	if (rc != 0) return fail("closefail create", rc);
	g_fail_write_at = 0;
	rc = fat_engine_sync(vol);
	if (rc == 0) return fail("close failure swallowed", 0);
	g_fail_write_at = -1;
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("close retry", rc);
	rc = fat_engine_stat(vol, "/closefail.bin", &st);
	if (rc != 0 || st.size != CHUNK_SIZE) return fail("closefail size", rc);

	/* Failed first-chunk write plus failed close must keep the exclusive unlink
	 * pending until a later sync can close and remove the file. */
	g_fail_write_at = 1;
	g_fail_sync_at = 0;
	rc = fat_engine_write_file(vol, "/cleanup.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE, 2);
	if (rc != FAT_ENGINE_CLEANUP_FAILED) return fail("cleanup failure not reported", rc);
	g_fail_write_at = -1;
	g_fail_sync_at = -1;
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("cleanup sync", rc);
	rc = fat_engine_stat(vol, "/cleanup.bin", &st);
	if (rc == 0) return fail("cleanup target survived", 0);

	/* Switching to another volume must record the failed close on the writer's
	 * volume, so its next sync retries CTRL_SYNC instead of reporting success. */
	{
		uint64_t vol2 = 0;
		int sync_before;
		rc = fat_engine_mount(block, SECTOR_SIZE, SECTOR_COUNT, &kind, &vol2);
		if (rc != 0) return fail("mount second volume", rc);
		rc = fat_engine_write_file(vol, "/switcha.bin", 0, chunk, CHUNK_SIZE,
					   &written, CHUNK_SIZE, 2);
		if (rc != 0) return fail("switcha create", rc);
		g_fail_sync_at = 0;
		rc = fat_engine_write_file(vol2, "/switchb.bin", 0, chunk, CHUNK_SIZE,
					   &written, CHUNK_SIZE, 2);
		if (rc == 0) return fail("switch close failure swallowed", 0);
		g_fail_sync_at = -1;
		sync_before = g_sync_count;
		rc = fat_engine_sync(vol);
		if (rc != 0) return fail("switch a sync", rc);
		if (g_sync_count <= sync_before) return fail("switch a barrier not retried", 0);
		rc = fat_engine_stat(vol, "/switcha.bin", &st);
		if (rc != 0 || st.size != CHUNK_SIZE) return fail("switcha size", rc);
		rc = fat_engine_umount(vol2);
		if (rc != 0) return fail("umount second volume", rc);
	}

	/* Structural ops must report an unflushed session instead of mutating. */
	rc = fat_engine_write_file(vol, "/struct.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE, 2);
	if (rc != 0) return fail("struct create", rc);
	g_fail_write_at = 0;
	rc = fat_engine_delete(vol, "/struct.bin");
	if (rc == 0) return fail("delete swallowed close error", 0);
	g_fail_write_at = -1;
	rc = fat_engine_delete(vol, "/struct.bin");
	if (rc != 0) return fail("delete retry", rc);

	/* A create request must close a matching append session and re-open. */
	rc = fat_engine_write_file(vol, "/same.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE * 2, 2);
	if (rc != 0) return fail("same create", rc);
	rc = fat_engine_write_file(vol, "/same.bin", CHUNK_SIZE, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE * 2, 2);
	if (rc == 0) return fail("exclusive recreate accepted", 0);
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("same sync", rc);
	rc = fat_engine_stat(vol, "/same.bin", &st);
	if (rc != 0 || st.size != CHUNK_SIZE) return fail("same size", rc);
	rc = fat_engine_delete(vol, "/same.bin");
	if (rc != 0) return fail("same delete", rc);

	/* CREATE_ALWAYS at the current offset must truncate, not append through
	 * the open session. */
	rc = fat_engine_write_file(vol, "/trunc.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE * 2, 2);
	if (rc != 0) return fail("trunc create", rc);
	rc = fat_engine_write_file(vol, "/trunc.bin", CHUNK_SIZE, chunk, CHUNK_SIZE,
				   &written, CHUNK_SIZE * 2, 1);
	if (rc != 0) return fail("trunc recreate", rc);
	rc = fat_engine_sync(vol);
	if (rc != 0) return fail("trunc sync", rc);
	{
		uint8_t byte = 0xff;
		size_t read = 0;
		rc = fat_engine_read_file(vol, "/trunc.bin", CHUNK_SIZE / 2, &byte, 1, &read);
		if (rc != 0 || read != 1 || byte != 0) return fail("trunc stale data", rc);
	}
	rc = fat_engine_stat(vol, "/trunc.bin", &st);
	if (rc != 0 || st.size != CHUNK_SIZE * 2) return fail("trunc size", rc);
	rc = fat_engine_delete(vol, "/trunc.bin");
	if (rc != 0) return fail("trunc delete", rc);

	AllocProbe probe = {0, 0, 0, 0, 0, 0, 0, 0};
	rc = fat_engine_allocate_filled_file(vol, "/filled.bin", 12345u, 0xA5u,
					     alloc_cancel, alloc_progress, &probe);
	if (rc != 0) return fail("allocate filled", rc);
	if (probe.progress_calls == 0 || probe.done != 12345u || probe.total != 12345u)
		return fail("allocate progress", 0);
	rc = fat_engine_stat(vol, "/filled.bin", &st);
	if (rc != 0 || st.size != 12345u) return fail("allocate filled size", rc);
	{
		uint8_t probe[16];
		size_t read = 0;
		rc = fat_engine_read_file(vol, "/filled.bin", 12345u - sizeof(probe),
					  probe, sizeof(probe), &read);
		if (rc != 0 || read != sizeof(probe)) return fail("allocate read", rc);
		for (size_t i = 0; i < sizeof(probe); i++) {
			if (probe[i] != 0xA5u) return fail("allocate fill byte", 0);
		}
	}
	rc = fat_engine_delete(vol, "/filled.bin");
	if (rc != 0) return fail("allocate delete", rc);

	/* Allocation must never truncate an existing image. */
	rc = fat_engine_allocate_filled_file(vol, "/exists.bin", 4096u, 0x11u,
					     NULL, NULL, NULL);
	if (rc != 0) return fail("exclusive create", rc);
	rc = fat_engine_allocate_filled_file(vol, "/exists.bin", 8192u, 0x22u,
					     NULL, NULL, NULL);
	if (rc != FR_EXIST) return fail("existing image overwritten", rc);
	rc = fat_engine_stat(vol, "/exists.bin", &st);
	if (rc != 0 || st.size != 4096u) return fail("existing image size changed", rc);
	{
		uint8_t byte = 0;
		size_t read = 0;
		rc = fat_engine_read_file(vol, "/exists.bin", 0, &byte, 1, &read);
		if (rc != 0 || read != 1 || byte != 0x11u)
			return fail("existing image content changed", rc);
	}
	rc = fat_engine_delete(vol, "/exists.bin");
	if (rc != 0) return fail("exclusive delete", rc);

	/* A callback that re-enters fat_engine must fail fast, not deadlock. */
	memset(&probe, 0, sizeof(probe));
	probe.vol = vol;
	probe.reenter = 1;
	rc = fat_engine_allocate_filled_file(vol, "/reentry.bin", 4096u, 0,
					     NULL, alloc_progress, &probe);
	if (rc != 0) return fail("reentry allocate", rc);
	if (probe.reentry_rc != FAT_ENGINE_BUSY)
		return fail("callback reentry not blocked", probe.reentry_rc);
	rc = fat_engine_delete(vol, "/reentry.bin");
	if (rc != 0) return fail("reentry delete", rc);

	/* Cancellation after the first chunk removes the partial file. */
	memset(&probe, 0, sizeof(probe));
	probe.cancel_at = 2;
	rc = fat_engine_allocate_filled_file(vol, "/cancel.bin", 1024u * 1024u, 0x5Au,
					     alloc_cancel, alloc_progress, &probe);
	if (rc != FAT_ENGINE_CANCELLED) return fail("allocate cancel code", rc);
	if (probe.progress_calls == 0 || probe.done >= probe.total)
		return fail("allocate cancel progress", 0);
	rc = fat_engine_stat(vol, "/cancel.bin", &st);
	if (rc == 0) return fail("cancelled file survived", 0);

	/* A failed f_close during cleanup retains both the FIL and its unlink path.
	 * After the I/O recovers, unmount must retry f_close and then f_unlink. */
	{
		int cancel_calls = 0;
		rc = fat_engine_allocate_filled_file(vol, "/cleanupretry.bin",
						     2u * CHUNK_SIZE, 0x77u,
						     cancel_second_call,
						     arm_cleanup_write_failure,
						     &cancel_calls);
		if (rc != FAT_ENGINE_CANCELLED)
			return fail("cleanupretry cancel code", rc);
		if (g_fail_write_at != -1)
			return fail("cleanupretry close was not failed", 0);
		rc = fat_engine_umount(vol);
		if (rc != 0) return fail("cleanupretry umount", rc);
		vol = 0;
		rc = fat_engine_mount(block, SECTOR_SIZE, SECTOR_COUNT, &kind, &vol);
		if (rc != 0) return fail("cleanupretry remount", rc);
		rc = fat_engine_stat(vol, "/cleanupretry.bin", &st);
		if (rc == 0) return fail("cleanupretry target survived", 0);
	}

	rc = fat_engine_allocate_filled_file(vol, "/ext4.img", 2u * 1024u * 1024u, 0,
					     NULL, NULL, NULL);
	if (rc != 0) return fail("ext4 image allocate", rc);
	rc = fat_engine_format_file_as_ext4(vol, "/ext4.img", "HOSTTEST", NULL);
#ifndef USB_WITH_LWEXT4
	if (rc != -ENOTSUP) return fail("ext4 without engine", rc);
	rc = fat_engine_stat(vol, "/ext4.img", &st);
	if (rc != 0 || st.size != 2u * 1024u * 1024u)
		return fail("ENOTSUP removed image", rc);
#else
	if (rc != 0) return fail("ext4 format", rc);
	/* Format again and write /persistence.conf through a read-write mount. */
	rc = fat_engine_allocate_filled_file(vol, "/ext4p.img", 2u * 1024u * 1024u, 0,
					     NULL, NULL, NULL);
	if (rc != 0) return fail("ext4 persistence image allocate", rc);
	rc = fat_engine_format_file_as_ext4(vol, "/ext4p.img", "HOSTTEST", "key=value\n");
	if (rc != 0) return fail("ext4 persistence write", rc);
	(void)fat_engine_delete(vol, "/ext4p.img");
#endif
	/* -ENOTSUP unlinks the image; a successful format leaves it for cleanup. */
	(void)fat_engine_delete(vol, "/ext4.img");

	/*
	 * >511-fragment .dat: CREATE_LINKMAP must outgrow the initial
	 * 1024-entry CLMT and take the realloc path, then still format.
	 * A one-shot disk_read failure on the FAT sector CREATE_LINKMAP
	 * needs mid-walk must then hit the fallback (fil->err cleared,
	 * normal FAT-walk seeks) and still format.
	 */
	{
		uint32_t cluster_bytes = frag_cluster_bytes();
		int frag_want = 600;
		uint64_t frag_total;

		/* The formatter also demands >= 1 MiB; with tiny clusters that
		 * needs more than 600 one-cluster fragments. */
		if (cluster_bytes > 0) {
			uint64_t min_for_1mib =
				(1024ull * 1024ull + cluster_bytes - 1) / cluster_bytes + 16;

			if ((uint64_t)frag_want < min_for_1mib)
				frag_want = (int)min_for_1mib;
		}
		frag_total = (uint64_t)frag_want * cluster_bytes;
		int frag_count = 0;
		uint64_t frag_clusters = 0, frag_size = 0, mid_fat_lba = 0;

		if (cluster_bytes == 0) return fail("frag cluster size", 0);
		rc = create_fragmented_file(vol, cluster_bytes, frag_want);
		if (rc != 0) return fail("frag create", rc);
		rc = fat_engine_sync(vol);
		if (rc != 0) return fail("frag sync", rc);
		if (frag_chain_info(&frag_count, &frag_clusters, &frag_size,
				    &mid_fat_lba) != 0)
			return fail("frag chain parse", 0);
		if (frag_count <= 511) return fail("frag fragments <=511", frag_count);
		if (frag_clusters < 512 || frag_size != frag_total)
			return fail("frag size/clusters", (int)frag_size);
		printf("frag.dat: cluster=%u fragments=%d clusters=%llu size=%llu "
		       "mid_fat_lba=%llu\n",
		       cluster_bytes, frag_count,
		       (unsigned long long)frag_clusters,
		       (unsigned long long)frag_size,
		       (unsigned long long)mid_fat_lba);

#ifndef USB_WITH_LWEXT4
		rc = fat_engine_format_file_as_ext4(vol, "/frag.dat", "HOSTTEST", NULL);
		if (rc != -ENOTSUP) return fail("frag ext4 without engine", rc);
		rc = fat_engine_stat(vol, "/frag.dat", &st);
		if (rc != 0 || st.size != frag_total)
			return fail("frag ENOTSUP size", rc);
		{
			uint8_t byte = 0;
			size_t readn = 0;

			rc = fat_engine_read_file(vol, "/frag.dat", cluster_bytes,
						  &byte, 1, &readn);
			if (rc != 0 || readn != 1 || byte != 0x5A)
				return fail("frag ENOTSUP content", rc);
		}
#else
		rc = fat_engine_format_file_as_ext4(vol, "/frag.dat", "HOSTTEST", NULL);
		if (rc != 0) return fail("frag ext4 format (CLMT realloc)", rc);
		rc = fat_engine_stat(vol, "/frag.dat", &st);
		if (rc != 0 || st.size != frag_total)
			return fail("frag ext4 size", rc);
		{
			uint8_t magic[2] = {0, 0};
			size_t readn = 0;

			/* ext4 superblock magic at byte 1024 + 0x38. */
			rc = fat_engine_read_file(vol, "/frag.dat", 1080, magic,
						  sizeof(magic), &readn);
			if (rc != 0 || readn != sizeof(magic) || magic[0] != 0x53 ||
			    magic[1] != 0xEF)
				return fail("frag ext4 magic", rc);
		}
#endif
		g_fail_read_lba = (int64_t)mid_fat_lba;
		g_injected_read_failures = 0;
		rc = fat_engine_format_file_as_ext4(vol, "/frag.dat", "HOSTTEST", NULL);
#ifndef USB_WITH_LWEXT4
		if (rc != -ENOTSUP) return fail("frag fallback without engine", rc);
#else
		if (rc != 0) return fail("frag fallback format", rc);
#endif
		if (g_injected_read_failures != 1)
			return fail("frag read failure not injected",
				    g_injected_read_failures);
		rc = fat_engine_stat(vol, "/frag.dat", &st);
		if (rc != 0 || st.size != frag_total)
			return fail("frag fallback size", rc);
#ifdef USB_WITH_LWEXT4
		{
			uint8_t magic[2] = {0, 0};
			size_t readn = 0;

			rc = fat_engine_read_file(vol, "/frag.dat", 1080, magic,
						  sizeof(magic), &readn);
			if (rc != 0 || readn != sizeof(magic) || magic[0] != 0x53 ||
			    magic[1] != 0xEF)
				return fail("frag fallback magic", rc);
		}
#endif
		rc = fat_engine_delete(vol, "/frag.dat");
		if (rc != 0) return fail("frag delete", rc);
	}

	/*
	 * Format failure must not unlink a pre-existing image. This call creates
	 * nothing (f_open without FA_CREATE); Kotlin VentoyPersistence owns
	 * deletion of files it created (createdByUs), so the native layer must
	 * leave a pre-existing .dat in place and let the owner delete it (a
	 * second delete is FR_NO_FILE, which Kotlin ignores).
	 */
	{
		rc = fat_engine_allocate_filled_file(vol, "/keep.dat", 2u * 1024u * 1024u,
						     0xABu, NULL, NULL, NULL);
		if (rc != 0) return fail("keep.dat allocate", rc);
		/* One-shot underlying write failure makes lwext4 mkfs fail; without
		 * the ext engine the -ENOTSUP return is the failure path. Reset the
		 * injection so it cannot poison later writes in the no-engine build. */
		g_fail_write_at = 0;
		rc = fat_engine_format_file_as_ext4(vol, "/keep.dat", "HOSTTEST", NULL);
		g_fail_write_at = -1;
#ifdef USB_WITH_LWEXT4
		if (rc == 0) return fail("keep.dat injected mkfs failure", rc);
#else
		if (rc != -ENOTSUP) return fail("keep.dat format without engine", rc);
#endif
		rc = fat_engine_stat(vol, "/keep.dat", &st);
		if (rc != 0 || st.size != 2u * 1024u * 1024u)
			return fail("pre-existing dat removed on format failure", rc);
#ifndef USB_WITH_LWEXT4
		{
			uint8_t byte = 0;
			size_t readn = 0;

			rc = fat_engine_read_file(vol, "/keep.dat", 0, &byte, 1, &readn);
			if (rc != 0 || readn != 1 || byte != 0xAB)
				return fail("pre-existing dat content changed", rc);
		}
#endif
		/* A missing path fails without creating a stray file; removal of a
		 * freshly created .dat stays with its owner, as in Kotlin. */
		rc = fat_engine_format_file_as_ext4(vol, "/missing.dat", "HOSTTEST", NULL);
		if (rc == 0) return fail("missing.dat format accepted", rc);
		rc = fat_engine_stat(vol, "/missing.dat", &st);
		if (rc == 0) return fail("missing.dat created by failed format", rc);
		/* Owner cleanup still works, and a repeat delete is a harmless
		 * FR_NO_FILE (Kotlin runCatching ignores it; no double-unlink harm). */
		rc = fat_engine_delete(vol, "/keep.dat");
		if (rc != 0) return fail("keep.dat owner delete", rc);
		rc = fat_engine_delete(vol, "/keep.dat");
		if (rc != (int)FR_NO_FILE) return fail("keep.dat double delete", rc);
		rc = fat_engine_sync(vol);
		if (rc != 0) return fail("keep.dat sync", rc);
	}

	/* unmount alone must close the writer, not discard the last chunk. */
	rc = fat_engine_write_file(vol, "/nosync.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE, 2);
	if (rc != 0) return fail("nosync create", rc);
	rc = fat_engine_umount(vol);
	if (rc != 0) return fail("umount", rc);

	/* Remount proves the data and directory entries reached the medium. */
	vol = 0;
	rc = fat_engine_mount(block, SECTOR_SIZE, SECTOR_COUNT, &kind, &vol);
	if (rc != 0) return fail("remount", rc);
	rc = fat_engine_stat(vol, "/stream.bin", &st);
	if (rc != 0 || st.size != FILE_SIZE) return fail("remount size", rc);
	rc = fat_engine_stat(vol, "/nosync.bin", &st);
	if (rc != 0 || st.size != CHUNK_SIZE) return fail("unmount close size", rc);
	rc = check_tail(vol, "/stream.bin", chunk);
	if (rc != 0) return fail("remount tail", rc);

	/* A failed close must surface the error, invalidate the handle, and let a
	 * subsequent mount recover once transport I/O succeeds again. */
	rc = fat_engine_write_file(vol, "/umountfail.bin", 0, chunk, CHUNK_SIZE, &written,
				   CHUNK_SIZE, 2);
	if (rc != 0) return fail("umountfail create", rc);
	g_fail_write_at = 0;
	rc = fat_engine_umount(vol);
	if (rc == 0) return fail("umount swallowed close failure", 0);
	if (fat_engine_umount(vol) != (int)FR_INVALID_OBJECT)
		return fail("failed umount must invalidate", 0);
	g_fail_write_at = -1;
	vol = 0;
	rc = fat_engine_mount(block, SECTOR_SIZE, SECTOR_COUNT, &kind, &vol);
	if (rc != 0) return fail("umountfail remount", rc);
	rc = fat_engine_umount(vol);
	if (rc != 0) return fail("umount recovery", rc);
	printf("OK FAT streaming: %u bytes, no stale open handle\n", FILE_SIZE);
	free(g_image);
	return 0;
}
