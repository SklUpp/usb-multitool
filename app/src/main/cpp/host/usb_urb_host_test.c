/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * Host checks for the usbfs bulk URB fast path. Real usbfs is unavailable on
 * CI hosts, so ioctl/poll are injected: the test verifies submit arguments,
 * completion/status handling, timeout discard+reap ordering, and the errno
 * set that makes Kotlin fall back to 16 KiB bulkTransfer.
 */
#include <assert.h>
#include <errno.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include "usb_urb.h"

static unsigned char g_buffer[USB_URB_MAX_TRANSFER];

static int g_submit_errno;
static int g_poll_result = 1; /* 1 ready, 0 timeout, -1 error */
static int g_poll_errno;
static int g_poll_eintr;
static int g_poll_revents_extra;
static int g_reapndelay_eagain;
static int g_reapndelay_errno;
static int g_reap_blocking_errno;
static int g_status;
static int g_actual_length;
static int g_submit_calls;
static int g_discard_calls;
static int g_reap_calls;
static int g_reapndelay_calls;
static int g_reset_calls;
static int g_reset_errno;
static int g_last_poll_timeout;
static int g_submit_type;
static int g_submit_endpoint;
static void *g_submit_buffer;
static int g_submit_length;
static unsigned char g_submit_first[16];
static usb_urb_request *g_urb;

int usb_urb_test_ioctl(int fd, unsigned long request, void *arg)
{
	(void)fd;
	if (request == USBDEVFS_SUBMITURB) {
		g_submit_calls++;
		if (g_submit_errno) {
			errno = g_submit_errno;
			return -1;
		}
		g_urb = (usb_urb_request *)arg;
		g_submit_type = g_urb->type;
		g_submit_endpoint = g_urb->endpoint;
		g_submit_buffer = g_urb->buffer;
		g_submit_length = g_urb->buffer_length;
		memset(g_submit_first, 0, sizeof(g_submit_first));
		if (g_urb->buffer && g_urb->buffer_length > 0)
			memcpy(g_submit_first, g_urb->buffer,
				(size_t)(g_urb->buffer_length < (int)sizeof(g_submit_first)
					? g_urb->buffer_length : (int)sizeof(g_submit_first)));
		return 0;
	}
	if (request == USBDEVFS_RESET) {
		g_reset_calls++;
		if (g_reset_errno) {
			errno = g_reset_errno;
			return -1;
		}
		return 0;
	}
	if (request == USBDEVFS_DISCARDURB) {
		g_discard_calls++;
		return 0;
	}
	if (request == USBDEVFS_REAPURBNDELAY) {
		g_reapndelay_calls++;
		if (g_reapndelay_eagain > 0) {
			g_reapndelay_eagain--;
			errno = EAGAIN;
			return -1;
		}
		if (g_reapndelay_errno) {
			errno = g_reapndelay_errno;
			return -1;
		}
		assert(g_urb != NULL);
		*(void **)arg = g_urb;
		g_urb->status = g_status;
		g_urb->actual_length = g_actual_length;
		if (g_status >= 0 && g_actual_length > 0 &&
				(g_urb->endpoint & 0x80) != 0)
			memset(g_urb->buffer, 0x5A, (size_t)g_actual_length);
		return 0;
	}
	if (request == USBDEVFS_REAPURB) {
		g_reap_calls++;
		if (g_reap_blocking_errno) {
			errno = g_reap_blocking_errno;
			return -1;
		}
		*(void **)arg = g_urb;
		return 0;
	}
	errno = EINVAL;
	return -1;
}

int usb_urb_test_poll(struct pollfd *fds, nfds_t nfds, int timeout_ms)
{
	g_last_poll_timeout = timeout_ms;
	assert(nfds == 1);
	if (g_poll_eintr > 0) {
		g_poll_eintr--;
		errno = EINTR;
		return -1;
	}
	if (g_poll_result < 0) {
		errno = g_poll_errno;
		return -1;
	}
	if (g_poll_result == 0) return 0;
	fds[0].revents = POLLOUT | g_poll_revents_extra;
	return 1;
}

static void reset_mock(void)
{
	g_submit_errno = 0;
	g_poll_result = 1;
	g_poll_errno = 0;
	g_poll_eintr = 0;
	g_poll_revents_extra = 0;
	g_reapndelay_eagain = 0;
	g_reapndelay_errno = 0;
	g_reap_blocking_errno = 0;
	g_status = 0;
	g_actual_length = 0;
	g_submit_calls = 0;
	g_discard_calls = 0;
	g_reap_calls = 0;
	g_reapndelay_calls = 0;
	g_reset_calls = 0;
	g_reset_errno = 0;
	g_last_poll_timeout = 0;
	g_submit_type = 0;
	g_submit_endpoint = 0;
	g_submit_buffer = NULL;
	g_submit_length = 0;
	memset(g_submit_first, 0, sizeof(g_submit_first));
	g_urb = NULL;
}

static int call_bulk(int fd, unsigned char endpoint, void *buffer, int length,
		int timeout_ms)
{
	return usb_urb_bulk_transfer(fd, endpoint, buffer, length, timeout_ms, NULL);
}

static void test_unsupported_errno(void)
{
	assert(usb_urb_errno_unsupported(ENOTTY));
	assert(usb_urb_errno_unsupported(EINVAL));
	assert(usb_urb_errno_unsupported(ENOMEM));
	assert(usb_urb_errno_unsupported(EPERM));
	assert(usb_urb_errno_unsupported(ENOSYS));
	assert(!usb_urb_errno_unsupported(ETIMEDOUT));
	assert(!usb_urb_errno_unsupported(EIO));
	assert(!usb_urb_errno_unsupported(EPIPE));
}

static void test_rejects_bad_arguments(void)
{
	reset_mock();
	assert(call_bulk(-1, 0x81, g_buffer, 1024, 10) == -EINVAL);
	assert(call_bulk(3, 0x81, NULL, 1024, 10) == -EINVAL);
	assert(call_bulk(3, 0x81, g_buffer, 0, 10) == -EINVAL);
	assert(call_bulk(3, 0x81, g_buffer,
			USB_URB_MAX_TRANSFER + 1, 10) == -EINVAL);
	assert(g_submit_calls == 0);
}

static void test_submit_and_complete(void)
{
	int n;

	reset_mock();
	memset(g_buffer, 0, sizeof(g_buffer));
	g_actual_length = 4096;
	n = call_bulk(7, 0x81, g_buffer, 8192, 100);
	assert(n == 4096);
	assert(g_submit_calls == 1);
	assert(g_submit_type == USBDEVFS_URB_TYPE_BULK);
	assert(g_submit_endpoint == 0x81);
	assert(g_submit_buffer != NULL);
	assert(g_submit_buffer != g_buffer);
	assert(g_submit_length == 8192);
	assert(g_buffer[0] == 0x5A && g_buffer[4095] == 0x5A);
	assert(g_reapndelay_calls == 1);
	assert(g_discard_calls == 0);
	assert(g_reap_calls == 0);
}

static void test_out_copies_into_bounce(void)
{
	int n;

	reset_mock();
	memset(g_buffer, 0xA7, sizeof(g_buffer));
	g_actual_length = 8192;
	n = call_bulk(7, 0x02, g_buffer, 8192, 100);
	assert(n == 8192);
	assert(g_submit_first[0] == 0xA7);
	assert(g_submit_buffer != g_buffer);
}

static void test_submitted_flag(void)
{
	int submitted = -1;
	int n;

	reset_mock();
	g_submit_errno = ENOTTY;
	n = usb_urb_bulk_transfer(7, 0x81, g_buffer, 8192, 100, &submitted);
	assert(n == -ENOTTY);
	assert(submitted == 0);

	reset_mock();
	g_status = -EPIPE;
	submitted = -1;
	n = usb_urb_bulk_transfer(7, 0x81, g_buffer, 8192, 100, &submitted);
	assert(n == -EPIPE);
	assert(submitted == 1);
}

static void test_short_packet_and_zlp(void)
{
	int n;

	reset_mock();
	g_actual_length = 512;
	n = call_bulk(7, 0x81, g_buffer, 8192, 100);
	assert(n == 512);

	reset_mock();
	g_actual_length = 0;
	n = call_bulk(7, 0x81, g_buffer, 8192, 100);
	assert(n == 0);
}

static void test_urb_status_error(void)
{
	int n;

	reset_mock();
	g_status = -EPIPE;
	n = call_bulk(7, 0x02, g_buffer, 8192, 100);
	assert(n == -EPIPE);
}

static void test_submit_unsupported(void)
{
	int n;

	reset_mock();
	g_submit_errno = ENOTTY;
	n = call_bulk(7, 0x81, g_buffer, 8192, 100);
	assert(n == -ENOTTY);
	assert(g_poll_result == 1);
	assert(g_reapndelay_calls == 0);
	assert(g_discard_calls == 0);
}

static void test_timeout_discards_then_reaps(void)
{
	int n;

	reset_mock();
	g_poll_result = 0;
	n = call_bulk(7, 0x81, g_buffer, 8192, 10);
	assert(n == -ETIMEDOUT);
	assert(g_submit_calls == 1);
	assert(g_discard_calls == 1);
	assert(g_reap_calls == 1);
}

static void test_poll_error_discards_then_reaps(void)
{
	int n;

	reset_mock();
	g_poll_result = -1;
	g_poll_errno = EIO;
	n = call_bulk(7, 0x81, g_buffer, 8192, 10);
	assert(n == -EIO);
	assert(g_discard_calls == 1);
	assert(g_reap_calls == 1);
}

static void test_reap_errors_keep_original_errno(void)
{
	int n;

	reset_mock();
	g_poll_result = -1;
	g_poll_errno = EIO;
	g_reap_blocking_errno = EINVAL;
	n = call_bulk(7, 0x81, g_buffer, 8192, 10);
	assert(n == -EIO);

	reset_mock();
	g_reapndelay_errno = ENODEV;
	n = call_bulk(7, 0x81, g_buffer, 8192, 10);
	assert(n == -ENODEV);
	assert(g_discard_calls == 1);
	assert(g_reap_calls == 1);
}

static void test_poll_error_without_completion_discards(void)
{
	int n;

	reset_mock();
	g_poll_revents_extra = POLLERR;
	g_reapndelay_errno = EAGAIN;
	n = call_bulk(7, 0x81, g_buffer, 8192, 100);
	assert(n == -EIO);
	assert(g_discard_calls == 1);
	assert(g_reap_calls == 1);
}

static void test_eintr_and_eagain_retry(void)
{
	int n;

	reset_mock();
	g_poll_eintr = 1;
	g_reapndelay_eagain = 1;
	g_actual_length = 1024;
	n = call_bulk(7, 0x81, g_buffer, 8192, 100);
	assert(n == 1024);
	assert(g_submit_calls == 1);
	assert(g_discard_calls == 0);
}

static void test_zero_timeout_is_infinite(void)
{
	int n;

	reset_mock();
	g_poll_result = 0;
	n = call_bulk(7, 0x81, g_buffer, 8192, 0);
	assert(n == -ETIMEDOUT);
	assert(g_last_poll_timeout == -1);
	assert(g_discard_calls == 1);
	assert(g_reap_calls == 1);
}

static void test_unreapable_urb_leaks_and_returns_eio(void)
{
	int n;

	reset_mock();
	g_poll_result = -1;
	g_poll_errno = EIO;
	g_reap_blocking_errno = EPERM;
	n = call_bulk(7, 0x81, g_buffer, 8192, 10);
	assert(n == -EIO);
	assert(g_discard_calls == 1);
	assert(g_reap_calls == 1);
}

static void test_reset_device(void)
{
	reset_mock();
	assert(usb_urb_reset_device(-1) == -EINVAL);
	assert(g_reset_calls == 0);
	assert(usb_urb_reset_device(7) == 0);
	assert(g_reset_calls == 1);
	reset_mock();
	g_reset_errno = EPERM;
	assert(usb_urb_reset_device(7) == -EPERM);
	assert(g_reset_calls == 1);
}

static void test_context_reuses_slot_buffers(void)
{
	usb_urb_context *ctx;
	void *first;
	int n;

	reset_mock();
	ctx = usb_urb_context_create();
	assert(ctx != NULL);
	g_actual_length = 4096;
	n = usb_urb_bulk_transfer_ctx(ctx, 7, 0x81, g_buffer, 8192, 100, NULL);
	assert(n == 4096);
	first = g_submit_buffer;
	assert(first != NULL);

	reset_mock();
	g_actual_length = 4096;
	n = usb_urb_bulk_transfer_ctx(ctx, 7, 0x81, g_buffer, 8192, 100, NULL);
	assert(n == 4096);
	/* The same slot was recycled instead of allocating a new bounce buffer. */
	assert(g_submit_buffer == first);
	/* Reused slots must not leak the previous completion's status. */
	assert(g_submit_calls == 1);
	usb_urb_context_destroy(ctx);
}

static void test_poisoned_slot_is_not_reused_and_context_keeps_working(void)
{
	usb_urb_context *ctx;
	void *poisoned;
	void *fresh;
	void *again;
	int n;

	ctx = usb_urb_context_create();
	assert(ctx != NULL);

	reset_mock();
	g_poll_result = -1;
	g_poll_errno = EIO;
	g_reap_blocking_errno = EPERM;
	n = usb_urb_bulk_transfer_ctx(ctx, 7, 0x81, g_buffer, 8192, 10, NULL);
	assert(n == -EIO);
	poisoned = g_submit_buffer;
	assert(poisoned != NULL);

	reset_mock();
	g_actual_length = 1024;
	n = usb_urb_bulk_transfer_ctx(ctx, 7, 0x81, g_buffer, 8192, 100, NULL);
	assert(n == 1024);
	fresh = g_submit_buffer;
	/* The kernel may still own the leaked slot, so a fresh one is used. */
	assert(fresh != poisoned);

	reset_mock();
	g_actual_length = 1024;
	n = usb_urb_bulk_transfer_ctx(ctx, 7, 0x81, g_buffer, 8192, 100, NULL);
	assert(n == 1024);
	again = g_submit_buffer;
	assert(again == fresh);

	/* Destroy frees the clean slot; the poisoned one is intentionally leaked. */
	usb_urb_context_destroy(ctx);
}

static void test_distinct_contexts_do_not_share_slots(void)
{
	usb_urb_context *a = usb_urb_context_create();
	usb_urb_context *b = usb_urb_context_create();
	void *buffer_a;
	void *buffer_b;

	assert(a != NULL && b != NULL);
	reset_mock();
	g_actual_length = 512;
	assert(usb_urb_bulk_transfer_ctx(a, 7, 0x81, g_buffer, 8192, 100, NULL) == 512);
	buffer_a = g_submit_buffer;
	reset_mock();
	g_actual_length = 512;
	assert(usb_urb_bulk_transfer_ctx(b, 7, 0x81, g_buffer, 8192, 100, NULL) == 512);
	buffer_b = g_submit_buffer;
	assert(buffer_a != buffer_b);
	usb_urb_context_destroy(a);
	usb_urb_context_destroy(b);
}

int main(void)
{
	test_unsupported_errno();
	test_rejects_bad_arguments();
	test_submit_and_complete();
	test_out_copies_into_bounce();
	test_submitted_flag();
	test_short_packet_and_zlp();
	test_urb_status_error();
	test_submit_unsupported();
	test_timeout_discards_then_reaps();
	test_poll_error_discards_then_reaps();
	test_reap_errors_keep_original_errno();
	test_poll_error_without_completion_discards();
	test_eintr_and_eagain_retry();
	test_zero_timeout_is_infinite();
	test_unreapable_urb_leaks_and_returns_eio();
	test_reset_device();
	test_context_reuses_slot_buffers();
	test_poisoned_slot_is_not_reused_and_context_keeps_working();
	test_distinct_contexts_do_not_share_slots();
	puts("usb_urb_host_test: OK");
	return 0;
}
