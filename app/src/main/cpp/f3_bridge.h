/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * AltraMayor/f3 probe bridge over the shared usb_block contract.
 *
 * The concrete f3 device reads/writes through usb_block_* and wraps itself in
 * f3's safe device (min_memory=1) so probe writes are restored afterwards.
 * f3 has no cancellation hook, so the device callbacks cooperate: a cancelled
 * or failed I/O aborts the probe and the saved blocks are still recovered.
 */
#ifndef USB_MULTITOOL_F3_BRIDGE_H
#define USB_MULTITOOL_F3_BRIDGE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* f3 enum fake_type order. */
enum f3_fake_type {
	F3_FAKE_GOOD = 0,
	F3_FAKE_BAD = 1,
	F3_FAKE_LIMBO = 2,
	F3_FAKE_WRAPAROUND = 3,
	F3_FAKE_CHAIN = 4,
};

/* Result status outside f3's range. */
#define F3_PROBE_OK 0
#define F3_PROBE_ERR_CANCELLED (-1000)
#define F3_PROBE_ERR_OOM (-1001)
#define F3_PROBE_ERR_GEOMETRY (-1002)
#define F3_PROBE_ERR_IO (-1003)

/* Fast in-memory budget; beyond this, saved blocks spill to an unlinked file. */
#define F3_RAM_SAVED_BYTES (16ULL * 1024 * 1024)
/* Total saved-block budget (RAM + spill). f3's cache search can write ~2 GiB
 * even on a GOOD drive, so this must not be a small RAM-only cap. */
#define F3_PROBE_MAX_SAVED_BYTES (2ULL * 1024 * 1024 * 1024 + 256ULL * 1024 * 1024)

struct f3_probe_callbacks {
	/* Return 0 on success. Called only if f3 asks for a device reset. */
	int (*reset)(void *ctx);
	void *reset_ctx;
	/* Return nonzero to abort the probe. Ignored while restoring blocks. */
	int (*cancelled)(void *ctx);
	void *cancel_ctx;
	/* done/total bytes, called at most every F3_PROGRESS_STEP_BYTES. */
	void (*progress)(void *ctx, uint64_t done, uint64_t total);
	void *progress_ctx;
};

struct f3_probe_result {
	int status; /* F3_PROBE_OK or a negative status/errno */
	int fake_type; /* enum f3_fake_type when status == F3_PROBE_OK */
	uint64_t real_size_byte;
	uint64_t announced_size_byte;
	uint64_t cache_size_byte;
	int wrap;
	unsigned int block_order;
	int restored_ok;
};

/*
 * Runs probe_device() on a block handle (registered usb_block ops).
 * Returns F3_PROBE_OK or a negative status and always fills *out.
 */
int f3_probe_run(uint64_t block_handle, uint64_t sector_size,
		uint64_t sector_count,
		const struct f3_probe_callbacks *callbacks,
		const char *cache_dir,
		struct f3_probe_result *out);

#ifdef __cplusplus
}
#endif

#endif /* USB_MULTITOOL_F3_BRIDGE_H */
