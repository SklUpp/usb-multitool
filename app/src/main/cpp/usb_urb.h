/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * Synchronous bulk URB transport for usbfs fds.
 *
 * Android's UsbDeviceConnection.bulkTransfer is capped at 16 KiB per call by
 * the legacy USBFS buffer path. Submitting one URB per request lets a single
 * ioctl move up to USB_URB_MAX_TRANSFER bytes. The caller owns the buffer for
 * the whole call; the URB is always reaped before returning.
 */
#ifndef USB_MULTITOOL_USB_URB_H
#define USB_MULTITOOL_USB_URB_H

#include <stddef.h>
#include <sys/ioctl.h>

#ifdef __cplusplus
extern "C" {
#endif

/*
 * Hard ceiling for one URB. Do not raise this above 64 KiB without first
 * probing USBDEVFS_GET_CAPABILITIES (kernel support for large transfers is
 * not universal) and keeping a graceful -ENOMEM/-EINVAL fallback to the
 * 16 KiB synchronous bulkTransfer loop.
 */
#define USB_URB_MAX_TRANSFER (64 * 1024)

/*
 * Prefer the kernel ABI header when the sysroot has it. NDK versions that
 * omit it fall back to a layout-compatible copy below.
 */
#if defined(__has_include)
#if __has_include(<linux/usbdevice_fs.h>)
#include <linux/usbdevice_fs.h>
#define USB_URB_KERNEL_HEADER 1
#endif
#endif

#ifdef USB_URB_KERNEL_HEADER
typedef struct usbdevfs_urb usb_urb_request;
#else
struct usb_urb_request {
	unsigned char type;
	unsigned char endpoint;
	int status;
	unsigned int flags;
	void *buffer;
	int buffer_length;
	int actual_length;
	int start_frame;
	union {
		int number_of_packets;
		unsigned int stream_id;
	} u;
	int error_count;
	unsigned int signr;
	void *usercontext;
};
typedef struct usb_urb_request usb_urb_request;
#endif

#ifndef USBDEVFS_URB_TYPE_BULK
#define USBDEVFS_URB_TYPE_BULK 3
#endif
#ifndef USBDEVFS_SUBMITURB
#define USBDEVFS_SUBMITURB _IOR('U', 10, usb_urb_request)
#endif
#ifndef USBDEVFS_DISCARDURB
#define USBDEVFS_DISCARDURB _IO('U', 11)
#endif
#ifndef USBDEVFS_REAPURB
#define USBDEVFS_REAPURB _IOW('U', 12, void *)
#endif
#ifndef USBDEVFS_REAPURBNDELAY
#define USBDEVFS_REAPURBNDELAY _IOW('U', 13, void *)
#endif
#ifndef USBDEVFS_RESET
#define USBDEVFS_RESET _IO('U', 20)
#endif

/*
 * True for errno values that mean this kernel/usbfs path cannot serve bulk
 * URBs at all (unsupported ioctl, no memory for the async list, permission,
 * or the syscall is missing). Transient pipe errors must not disable it.
 */
int usb_urb_errno_unsupported(int err);

/*
 * One synchronous bulk transfer on usbfs fd.
 * Returns bytes transferred (>= 0) or -errno. A zero length is invalid.
 * [out_submitted] is set to 1 once USBDEVFS_SUBMITURB succeeded; a negative
 * return with *out_submitted == 0 means the kernel rejected submission and
 * the caller may safely fall back to another transport.
 *
 * This entry point allocates the URB and bounce buffer per call. Long-lived
 * channels should create a reused context instead.
 */
int usb_urb_bulk_transfer(int fd, unsigned char endpoint, void *buffer,
		int length, int timeout_ms, int *out_submitted);

/*
 * Reusable transport context: a bounded (2-slot) pool of URB + bounce buffers
 * so a channel's steady-state transfers do not calloc/malloc/free 64 KiB per
 * chunk. Calls on one context are serialized through a short internal lock.
 *
 * Safety: a slot whose URB could not be reaped after an abort is poisoned and
 * never freed or reused, because the kernel may still reference its buffer.
 * Only the owner destroys a context, and only while no transfer is in flight.
 */
typedef struct usb_urb_context usb_urb_context;

usb_urb_context *usb_urb_context_create(void);

/* Frees every clean slot; poisoned (kernel-owned) slots are intentionally leaked. */
void usb_urb_context_destroy(usb_urb_context *ctx);

/* Same contract as usb_urb_bulk_transfer, reusing [ctx]'s buffers. */
int usb_urb_bulk_transfer_ctx(usb_urb_context *ctx, int fd,
		unsigned char endpoint, void *buffer, int length,
		int timeout_ms, int *out_submitted);

/*
 * Bounce-copy hook for callers that cannot hand the kernel a stable native
 * pointer (e.g. a JNI heap ByteArray). The transfer core owns the slot and
 * its bounce buffer; [copy] is invoked with that bounce buffer:
 *  - OUT endpoint: before SUBMITURB, copy exactly [length] bytes into
 *    bounce (the requested transfer length);
 *  - IN endpoint: after the URB is reaped, copy [length] bytes out of
 *    bounce (the kernel-reported actual_length).
 * [is_in] is 1 for IN, 0 for OUT. Returns 0 on success or a positive errno.
 * An OUT failure aborts before submission ([*out_submitted] stays 0); an IN
 * failure is reported after submission ([*out_submitted] == 1) so the caller
 * must not replay the transfer. [user] must be non-NULL when [copy] is set.
 * The callback runs while the context lock is held, so it must not re-enter
 * the same context.
 */
typedef int (*usb_urb_bounce_copy_fn)(void *user, unsigned char *bounce,
		int length, int is_in);

/* Same contract as usb_urb_bulk_transfer_ctx, but bytes move through [copy]
 * into/from the slot bounce buffer instead of a caller pointer. A NULL
 * [ctx] uses a one-shot slot. */
int usb_urb_bulk_transfer_ctx_bounce(usb_urb_context *ctx, int fd,
		unsigned char endpoint, int length, int timeout_ms,
		int *out_submitted, usb_urb_bounce_copy_fn copy, void *user);

/* One-shot variant of usb_urb_bulk_transfer_ctx_bounce. */
int usb_urb_bulk_transfer_bounce(int fd, unsigned char endpoint, int length,
		int timeout_ms, int *out_submitted,
		usb_urb_bounce_copy_fn copy, void *user);

/* USBDEVFS_RESET. Returns 0 on success or -errno. */
int usb_urb_reset_device(int fd);

#ifdef __cplusplus
}
#endif

#endif /* USB_MULTITOOL_USB_URB_H */
