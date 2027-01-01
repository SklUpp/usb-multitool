/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * Host checks for the f3 bridge using f3's own file-backed fake flash.
 * Exercises a good device, a limbo device, and a wraparound device, and
 * verifies that every probe write is restored.
 */
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "f3_bridge.h"
#include "libdevs.h"
#include "libutils.h"
#include "usb_block.h"

#define F3_TEST_SECTOR 512u
#define GOOD_SIZE (8ULL * MEGABYTE_SIZE)
#define LIMBO_REAL (3ULL * MEGABYTE_SIZE)
#define WRAP_REAL (2ULL * MEGABYTE_SIZE)
#define ANNOUNCED_SIZE (8ULL * MEGABYTE_SIZE)
#define WRAP_ANNOUNCED (9ULL * MEGABYTE_SIZE / 2)

static int g_progress_calls;
static uint64_t g_progress_last_done;
static uint64_t g_progress_total;

/* Bridge device-command counters: fake_read/fake_write are reached only via
 * usb_block_read/write, never by the direct fake-device reads used for the
 * before/after snapshots, so these count exactly the bridge's own I/O. */
static int g_counting;
static uint64_t g_rd_calls, g_rd_sectors, g_rd_single, g_rd_max;
static uint64_t g_wr_calls, g_wr_sectors, g_wr_single, g_wr_max;
/* Writes since the last device read. Restore runs after the probe's last
 * read, so at the end of a run this segment is the restore writes (plus any
 * trailing probe writes, which are likewise batched upstream). */
static uint64_t g_post_calls, g_post_sectors, g_post_single, g_post_max;

static void count_io(int writing, uint32_t sectors)
{
	if (!g_counting || sectors == 0)
		return;
	if (writing) {
		g_wr_calls++;
		g_post_calls++;
		g_wr_sectors += sectors;
		g_post_sectors += sectors;
		if (sectors == 1) {
			g_wr_single++;
			g_post_single++;
		}
		if (sectors > g_wr_max)
			g_wr_max = sectors;
		if (sectors > g_post_max)
			g_post_max = sectors;
	} else {
		g_rd_calls++;
		g_rd_sectors += sectors;
		if (sectors == 1)
			g_rd_single++;
		if (sectors > g_rd_max)
			g_rd_max = sectors;
		g_post_calls = g_post_sectors = g_post_single = g_post_max = 0;
	}
}

static void reset_io_counters(void)
{
	g_counting = 0;
	g_rd_calls = g_rd_sectors = g_rd_single = g_rd_max = 0;
	g_wr_calls = g_wr_sectors = g_wr_single = g_wr_max = 0;
	g_post_calls = g_post_sectors = g_post_single = g_post_max = 0;
}

static void print_io_counters(const char *name)
{
	printf("%s: io reads=%llu calls/%llu sectors (single=%llu max=%llu)"
		" writes=%llu calls/%llu sectors (single=%llu max=%llu)"
		" post-read writes=%llu calls/%llu sectors (single=%llu max=%llu)\n",
		name,
		(unsigned long long)g_rd_calls, (unsigned long long)g_rd_sectors,
		(unsigned long long)g_rd_single, (unsigned long long)g_rd_max,
		(unsigned long long)g_wr_calls, (unsigned long long)g_wr_sectors,
		(unsigned long long)g_wr_single, (unsigned long long)g_wr_max,
		(unsigned long long)g_post_calls,
		(unsigned long long)g_post_sectors,
		(unsigned long long)g_post_single,
		(unsigned long long)g_post_max);
}

static int fake_read(void *ctx, uint64_t lba, void *buf, uint32_t sectors)
{
	struct device *dev = (struct device *)ctx;
	count_io(0, sectors);
	return dev_read_blocks(dev, (char *)buf, lba,
		lba + (uint64_t)sectors - 1);
}

static int fake_write(void *ctx, uint64_t lba, const void *buf,
		uint32_t sectors)
{
	struct device *dev = (struct device *)ctx;
	count_io(1, sectors);
	return dev_write_blocks(dev, (const char *)buf, lba,
		lba + (uint64_t)sectors - 1);
}

static int fake_sync(void *ctx)
{
	(void)ctx;
	return 0;
}

static int probe_reset(void *ctx)
{
	int *calls = (int *)ctx;
	(*calls)++;
	return 0;
}

static int probe_cancelled(void *ctx)
{
	(void)ctx;
	return 0;
}

static void probe_progress(void *ctx, uint64_t done, uint64_t total)
{
	(void)ctx;
	g_progress_calls++;
	g_progress_last_done = done;
	g_progress_total = total;
}

static void make_temp_path(char *path, size_t cap, int case_id)
{
	const char *tmpdir = getenv("TMPDIR");
	int fd;

	if (!tmpdir || !*tmpdir) tmpdir = "/tmp";
	snprintf(path, cap, "%s/f3_host_%d_XXXXXX", tmpdir, case_id);
	fd = mkstemp(path);
	assert(fd >= 0);
	close(fd);
	assert(unlink(path) == 0);
}

/* Dense sequential probe writes must be saved and restored in batches: the
 * 64 KiB cap is 128 sectors here, and per-sector I/O would keep every call
 * at one sector (and the post-read segment at ~1 sector/call). The limbo
 * probe writes short scattered ranges instead, so it is exempt. */
static void assert_batched_io(void)
{
	/* The bridge caps one batch at 64 KiB = 128 sectors here; requiring 128
	 * pins the real cap instead of any smaller batching (e.g. 32 KiB). */
	assert(g_rd_max >= 128);
	assert(g_post_max >= 128);
	assert(g_post_sectors >= 3 * g_post_calls);
	assert(g_post_single * 8 <= g_post_sectors);
}

static void fill_device(struct device *dev, uint64_t bytes, uint8_t seed)
{
	uint8_t buf[1024 * 1024];
	uint64_t blocks = bytes / F3_TEST_SECTOR;
	uint64_t pos = 0;

	for (uint64_t i = 0; i < sizeof(buf); i++)
		buf[i] = (uint8_t)(seed ^ (i * 31u));
	while (pos < blocks) {
		uint64_t n = blocks - pos;

		if (n > sizeof(buf) / F3_TEST_SECTOR)
			n = sizeof(buf) / F3_TEST_SECTOR;
		assert(dev_write_blocks(dev, (const char *)buf, pos, pos + n - 1) == 0);
		pos += n;
	}
}

static void run_case(const char *name, uint64_t real_size, uint64_t announced,
		int wrap, enum f3_fake_type expected_type, uint64_t expected_real,
		int expect_batched)
{
	char path[512];
	struct device *fake;
	struct f3_probe_result result;
	struct f3_probe_callbacks cb;
	uint8_t *before = NULL;
	uint8_t *after = NULL;
	uint64_t blocks = announced / F3_TEST_SECTOR;
	int reset_calls = 0;
	int rc;

	make_temp_path(path, sizeof(path), (int)real_size);
	fake = create_file_device(path, real_size, announced, wrap,
		SECTOR_ORDER, -1, 0, 0);
	assert(fake != NULL);
	fill_device(fake, announced, 0x5A);

	before = (uint8_t *)malloc(announced);
	after = (uint8_t *)malloc(announced);
	assert(before && after);
	assert(dev_read_blocks(fake, (char *)before, 0, blocks - 1) == 0);

	assert(usb_block_register_raw(1, F3_TEST_SECTOR, announced / F3_TEST_SECTOR,
		fake_read, fake_write, fake_sync, fake) == 0);

	memset(&cb, 0, sizeof(cb));
	cb.reset = probe_reset;
	cb.reset_ctx = &reset_calls;
	cb.cancelled = probe_cancelled;
	cb.progress = probe_progress;
	g_progress_calls = 0;
	g_progress_last_done = 0;
	g_progress_total = 0;

	memset(&result, 0, sizeof(result));
	reset_io_counters();
	g_counting = 1;
	rc = f3_probe_run(1, F3_TEST_SECTOR, announced / F3_TEST_SECTOR, &cb, NULL, &result);
	g_counting = 0;
	usb_block_unregister(1);
	print_io_counters(name);

	assert(rc == F3_PROBE_OK);
	assert(result.status == F3_PROBE_OK);
	assert(result.fake_type == (int)expected_type);
	assert(result.announced_size_byte == announced);
	assert(result.real_size_byte == expected_real);
	assert(result.restored_ok == 1);
	assert(g_progress_calls > 0);
	assert(g_progress_total > 0);
	assert(g_progress_last_done <= g_progress_total);
	if (expect_batched)
		assert_batched_io();

	assert(dev_read_blocks(fake, (char *)after, 0, blocks - 1) == 0);
	if (memcmp(before, after, (size_t)announced) != 0) {
		fprintf(stderr, "%s: blocks were not restored\n", name);
		assert(0);
	}

	printf("%s: type=%d real=%llu announced=%llu restored=%d\n",
		name, result.fake_type,
		(unsigned long long)result.real_size_byte,
		(unsigned long long)result.announced_size_byte,
		result.restored_ok);

	free(before);
	free(after);
	free_device(fake);
}

static uint64_t hash_device(struct device *dev, uint64_t bytes)
{
	uint8_t buf[1024 * 1024];
	uint64_t blocks = bytes / F3_TEST_SECTOR;
	uint64_t pos = 0;
	uint64_t hash = 1469598103934665603ULL;

	while (pos < blocks) {
		uint64_t n = blocks - pos;

		if (n > sizeof(buf) / F3_TEST_SECTOR)
			n = sizeof(buf) / F3_TEST_SECTOR;
		assert(dev_read_blocks(dev, (char *)buf, pos, pos + n - 1) == 0);
		for (uint64_t i = 0; i < n * F3_TEST_SECTOR; i++) {
			hash ^= buf[i];
			hash *= 1099511628211ULL;
		}
		pos += n;
	}
	return hash;
}

static void run_large_case(void)
{
	const uint64_t size = 512ULL * MEGABYTE_SIZE;
	char path[512];
	struct device *fake;
	struct f3_probe_result result;
	struct f3_probe_callbacks cb;
	uint64_t before, after;
	int rc;

	make_temp_path(path, sizeof(path), 512);
	fake = create_file_device(path, size, size, 29, SECTOR_ORDER, -1, 0, 0);
	assert(fake != NULL);

	assert(usb_block_register_raw(1, F3_TEST_SECTOR, size / F3_TEST_SECTOR,
		fake_read, fake_write, fake_sync, fake) == 0);
	before = hash_device(fake, size);

	memset(&cb, 0, sizeof(cb));
	cb.cancelled = probe_cancelled;
	cb.progress = probe_progress;
	memset(&result, 0, sizeof(result));
	reset_io_counters();
	g_counting = 1;
	rc = f3_probe_run(1, F3_TEST_SECTOR, size / F3_TEST_SECTOR, &cb, NULL, &result);
	g_counting = 0;
	usb_block_unregister(1);
	print_io_counters("large");

	after = hash_device(fake, size);
	if (rc != F3_PROBE_OK || result.status != F3_PROBE_OK) {
		fprintf(stderr, "large: rc=%d status=%d real=%llu restored=%d\n",
			rc, result.status, (unsigned long long)result.real_size_byte,
			result.restored_ok);
	}
	assert(rc == F3_PROBE_OK);
	assert(result.status == F3_PROBE_OK);
	assert(result.fake_type == F3_FAKE_GOOD);
	assert(result.real_size_byte == size);
	assert(result.announced_size_byte == size);
	assert(result.restored_ok == 1);
	assert_batched_io();
	assert(before == after);

	printf("large: type=%d real=%llu announced=%llu restored=%d\n",
		result.fake_type, (unsigned long long)result.real_size_byte,
		(unsigned long long)result.announced_size_byte,
		result.restored_ok);
	free_device(fake);
}

int main(void)
{
	/* f3's own unit-test parameters: good needs announced <= 2^wrap. */
	run_case("good", GOOD_SIZE, ANNOUNCED_SIZE, 23, F3_FAKE_GOOD, GOOD_SIZE, 1);
	run_case("limbo", LIMBO_REAL, ANNOUNCED_SIZE, 63, F3_FAKE_LIMBO,
		LIMBO_REAL, 0);
	run_case("wraparound", WRAP_REAL, WRAP_ANNOUNCED, 21,
		F3_FAKE_WRAPAROUND, WRAP_REAL, 1);
	/* Nonzero media > 16 MiB forces the RAM budget to spill to its temp file. */
	run_case("spill-64m", 64ULL * MEGABYTE_SIZE, 64ULL * MEGABYTE_SIZE, 26,
		F3_FAKE_GOOD, 64ULL * MEGABYTE_SIZE, 1);
	run_large_case();
	puts("f3_host_test: OK");
	return 0;
}
