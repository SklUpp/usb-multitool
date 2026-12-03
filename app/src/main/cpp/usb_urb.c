/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * usbfs bulk URB fast path. See usb_urb.h for the contract.
 *
 * usbfs reports URB completion through poll(POLLOUT) and then
 * USBDEVFS_REAPURBNDELAY. On timeout/error the URB is discarded and reaped
 * before the buffer is released; the kernel must never keep a pointer into a
 * caller buffer after this function returns.
 */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include "usb_urb.h"

#include <errno.h>
#include <poll.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef USB_URB_HOST_TEST
extern int usb_urb_test_ioctl(int fd, unsigned long request, void *arg);
extern int usb_urb_test_poll(struct pollfd *fds, nfds_t nfds, int timeout_ms);
#define URB_IOCTL usb_urb_test_ioctl
#define URB_POLL usb_urb_test_poll
#else
#define URB_IOCTL ioctl
#define URB_POLL poll
#endif

static int urb_ioctl(int fd, unsigned long request, void *arg)
{
	return URB_IOCTL(fd, request, arg);
}

static int64_t monotonic_ms(void)
{
	struct timespec ts;

	if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
	return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

int usb_urb_errno_unsupported(int err)
{
	switch (err) {
	case ENOTTY:
	case EINVAL:
	case ENOMEM:
	case EPERM:
	case ENOSYS:
		return 1;
	default:
		return 0;
	}
}

/*
 * Discard and reap a submitted URB. Returns 1 only when the kernel can no
 * longer reference the URB (our completion was reaped, or the async list is
 * gone). Returning 0 means the URB must be leaked: freeing it could leave a
 * dangling kernel pointer.
 */
static int discard_and_reap(int fd, usb_urb_request *urb)
{
	(void)urb_ioctl(fd, (unsigned long)USBDEVFS_DISCARDURB, urb);
	for (;;) {
		void *done = NULL;

		if (urb_ioctl(fd, (unsigned long)USBDEVFS_REAPURB, &done) == 0) {
			if (done == urb)
				return 1;
			continue;
		}
		if (errno == EINTR) continue;
		if (errno == ENODEV || errno == EINVAL)
			return 1;
		return 0;
	}
}

static int abort_transfer(int fd, usb_urb_request *urb, unsigned char *bounce,
		int err)
{
	if (discard_and_reap(fd, urb)) {
		free(bounce);
		free(urb);
		return err;
	}
	/* Kernel still owns the URB: leak it and the bounce buffer. */
	return -EIO;
}

int usb_urb_bulk_transfer(int fd, unsigned char endpoint, void *buffer,
		int length, int timeout_ms, int *out_submitted)
{
	usb_urb_request *urb;
	unsigned char *bounce;
	int is_in;
	int64_t deadline;
	int infinite;

	if (out_submitted) *out_submitted = 0;
	if (fd < 0 || buffer == NULL || length <= 0 ||
			length > USB_URB_MAX_TRANSFER)
		return -EINVAL;

	urb = (usb_urb_request *)calloc(1, sizeof(*urb));
	bounce = (unsigned char *)malloc((size_t)length);
	if (!urb || !bounce) {
		free(bounce);
		free(urb);
		return -ENOMEM;
	}

	is_in = (endpoint & 0x80) != 0;
	if (!is_in) memcpy(bounce, buffer, (size_t)length);

	urb->type = USBDEVFS_URB_TYPE_BULK;
	urb->endpoint = endpoint;
	urb->buffer = bounce;
	urb->buffer_length = length;

	if (urb_ioctl(fd, (unsigned long)USBDEVFS_SUBMITURB, urb) < 0) {
		int err = errno;

		free(bounce);
		free(urb);
		return -err;
	}
	if (out_submitted) *out_submitted = 1;

	infinite = timeout_ms <= 0;
	deadline = infinite ? INT64_MAX : monotonic_ms() + timeout_ms;

	for (;;) {
		struct pollfd pfd;
		int remaining;
		int ready;
		int error_events;
		void *done = NULL;

		if (infinite) {
			remaining = -1;
		} else {
			int64_t left = deadline - monotonic_ms();

			if (left < 0)
				return abort_transfer(fd, urb, bounce, -ETIMEDOUT);
			remaining = (int)left;
		}

		pfd.fd = fd;
		pfd.events = POLLOUT;
		pfd.revents = 0;
		ready = URB_POLL(&pfd, 1, remaining);
		if (ready < 0) {
			if (errno == EINTR) continue;
			return abort_transfer(fd, urb, bounce, -errno);
		}
		if (ready == 0)
			return abort_transfer(fd, urb, bounce, -ETIMEDOUT);
		error_events = pfd.revents & (POLLERR | POLLHUP | POLLNVAL);

		if (urb_ioctl(fd, (unsigned long)USBDEVFS_REAPURBNDELAY,
				&done) < 0) {
			if (errno == EINTR) continue;
			if (errno == EAGAIN) {
				if (error_events)
					return abort_transfer(fd, urb, bounce, -EIO);
				continue;
			}
			return abort_transfer(fd, urb, bounce, -errno);
		}
		if (done != urb) {
			/* Single-owner fd contract: reaping another URB means
			 * ours may still be pending. */
			return abort_transfer(fd, urb, bounce, -EIO);
		}
		if (urb->actual_length < 0 || urb->actual_length > length) {
			free(bounce);
			free(urb);
			return -EIO;
		}
		if (is_in && urb->actual_length > 0)
			memcpy(buffer, bounce, (size_t)urb->actual_length);
		{
			int result = urb->status < 0 ? urb->status : urb->actual_length;

			free(bounce);
			free(urb);
			return result;
		}
	}
}

int usb_urb_reset_device(int fd)
{
	if (fd < 0) return -EINVAL;
	if (urb_ioctl(fd, (unsigned long)USBDEVFS_RESET, NULL) < 0)
		return -errno;
	return 0;
}
