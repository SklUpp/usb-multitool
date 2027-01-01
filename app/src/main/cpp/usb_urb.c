/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * usbfs bulk URB fast path. See usb_urb.h for the contract.
 *
 * usbfs reports URB completion through poll(POLLOUT) and then
 * USBDEVFS_REAPURBNDELAY. On timeout/error the URB is discarded and reaped
 * before the buffer is released; the kernel must never keep a pointer into a
 * caller buffer after this function returns.
 *
 * A channel-level context owns a bounded pool of URB + bounce buffers. An
 * abort that cannot prove the kernel dropped the URB poisons its slot: that
 * slot is never freed or reused (a dangling kernel pointer would corrupt an
 * unrelated transfer), which preserves the historical leak-on-abort rule while
 * still letting the channel keep transferring on a fresh slot.
 */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include "usb_urb.h"

#include <errno.h>
#include <poll.h>
#include <pthread.h>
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

#define URB_POOL_SLOTS 2

struct urb_slot {
	usb_urb_request *urb;
	unsigned char *bounce;
	/* Pool bookkeeping; guarded by the context lock. */
	int in_use;
	int poisoned;
};

struct usb_urb_context {
	/* Serializes whole transfers on this context (pool acquire through
	 * reap/release). Contenders sleep in the kernel instead of spinning:
	 * the lock is held across poll(), so a spinlock would burn a core. */
	pthread_mutex_t lock;
	struct urb_slot slots[URB_POOL_SLOTS];
	int slot_count;
};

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

static void context_lock(struct usb_urb_context *ctx)
{
	(void)pthread_mutex_lock(&ctx->lock);
}

static void context_unlock(struct usb_urb_context *ctx)
{
	(void)pthread_mutex_unlock(&ctx->lock);
}

/*
 * Returns 1 and fills [*out] with an idle slot from [ctx], or 0 when the pool
 * is exhausted/poisoned and the caller must use a one-shot slot. The pool is
 * allocated lazily; a failed allocation leaves the slot unused (its buffers
 * are retried on the next acquire).
 */
static int acquire_pooled_slot(struct usb_urb_context *ctx,
		struct urb_slot **out)
{
	struct urb_slot *slot = NULL;
	int i;

	if (ctx == NULL) return 0;
	/* Caller (usb_urb_bulk_transfer_ctx) holds the context lock for the
	 * whole acquire -> transfer -> release cycle, so slot state changes
	 * (in_use/poisoned) are serialized with other callers on this context. */
	for (i = 0; i < ctx->slot_count; i++) {
		struct urb_slot *candidate = &ctx->slots[i];

		if (candidate->in_use || candidate->poisoned) continue;
		candidate->in_use = 1;
		slot = candidate;
		break;
	}
	if (slot == NULL && ctx->slot_count < URB_POOL_SLOTS) {
		slot = &ctx->slots[ctx->slot_count++];
		slot->in_use = 1;
		slot->poisoned = 0;
	}
	if (slot == NULL) return 0;
	*out = slot;
	return 1;
}

static void release_pooled_slot(struct urb_slot *slot)
{
	slot->in_use = 0;
}

/*
 * Lazy buffer setup. Pooled slots always hold a USB_URB_MAX_TRANSFER bounce
 * buffer so every later call reuses it; a one-shot slot holds exactly [length].
 */
static int slot_prepare(struct urb_slot *slot, int length, int pooled)
{
	if (slot->urb == NULL) {
		slot->urb = (usb_urb_request *)calloc(1, sizeof(*slot->urb));
		if (slot->urb == NULL) return -ENOMEM;
	}
	if (slot->bounce == NULL) {
		size_t capacity = pooled ? (size_t)USB_URB_MAX_TRANSFER : (size_t)length;

		slot->bounce = (unsigned char *)malloc(capacity);
		if (slot->bounce == NULL) {
			free(slot->urb);
			slot->urb = NULL;
			return -ENOMEM;
		}
	}
	return 0;
}

static void slot_release_buffers(struct urb_slot *slot)
{
	free(slot->bounce);
	free(slot->urb);
	slot->bounce = NULL;
	slot->urb = NULL;
}

static int abort_transfer(int fd, struct urb_slot *slot, int pooled, int err)
{
	if (discard_and_reap(fd, slot->urb)) {
		if (!pooled) slot_release_buffers(slot);
		return err;
	}
	/* Kernel still owns the URB: leak it and the bounce buffer. */
	if (pooled) slot->poisoned = 1;
	return -EIO;
}

static int transfer_on_slot(int fd, unsigned char endpoint, void *buffer,
		int length, int timeout_ms, int *out_submitted,
		struct urb_slot *slot, int pooled,
		usb_urb_bounce_copy_fn copy, void *copy_user)
{
	usb_urb_request *urb;
	unsigned char *bounce;
	int is_in;
	int64_t deadline;
	int infinite;
	int rc = slot_prepare(slot, length, pooled);

	if (rc != 0) return rc;
	urb = slot->urb;
	bounce = slot->bounce;
	/* A pooled slot is reused, so clear status/actual_length from last time. */
	memset(urb, 0, sizeof(*urb));

	is_in = (endpoint & 0x80) != 0;
	if (!is_in) {
		if (copy != NULL) {
			rc = copy(copy_user, bounce, length, 0);
			if (rc != 0) {
				if (!pooled) slot_release_buffers(slot);
				return rc > 0 ? -rc : rc;
			}
		} else {
			memcpy(bounce, buffer, (size_t)length);
		}
	}

	urb->type = USBDEVFS_URB_TYPE_BULK;
	urb->endpoint = endpoint;
	urb->buffer = bounce;
	urb->buffer_length = length;

	if (urb_ioctl(fd, (unsigned long)USBDEVFS_SUBMITURB, urb) < 0) {
		int err = errno;

		if (!pooled) slot_release_buffers(slot);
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
				return abort_transfer(fd, slot, pooled, -ETIMEDOUT);
			remaining = (int)left;
		}

		pfd.fd = fd;
		pfd.events = POLLOUT;
		pfd.revents = 0;
		ready = URB_POLL(&pfd, 1, remaining);
		if (ready < 0) {
			if (errno == EINTR) continue;
			return abort_transfer(fd, slot, pooled, -errno);
		}
		if (ready == 0)
			return abort_transfer(fd, slot, pooled, -ETIMEDOUT);
		error_events = pfd.revents & (POLLERR | POLLHUP | POLLNVAL);

		if (urb_ioctl(fd, (unsigned long)USBDEVFS_REAPURBNDELAY,
				&done) < 0) {
			if (errno == EINTR) continue;
			if (errno == EAGAIN) {
				if (error_events)
					return abort_transfer(fd, slot, pooled, -EIO);
				continue;
			}
			return abort_transfer(fd, slot, pooled, -errno);
		}
		if (done != urb) {
			/* Single-owner fd contract: reaping another URB means
			 * ours may still be pending. */
			return abort_transfer(fd, slot, pooled, -EIO);
		}
		if (urb->actual_length < 0 || urb->actual_length > length) {
			if (!pooled) slot_release_buffers(slot);
			return -EIO;
		}
		if (is_in && urb->actual_length > 0) {
			if (copy != NULL) {
				int copy_rc = copy(copy_user, bounce,
						urb->actual_length, 1);

				if (copy_rc != 0) {
					if (!pooled) slot_release_buffers(slot);
					return copy_rc > 0 ? -copy_rc : copy_rc;
				}
			} else {
				memcpy(buffer, bounce, (size_t)urb->actual_length);
			}
		}
		{
			int result = urb->status < 0 ? urb->status : urb->actual_length;

			if (!pooled) slot_release_buffers(slot);
			return result;
		}
	}
}

usb_urb_context *usb_urb_context_create(void)
{
	struct usb_urb_context *ctx =
			(struct usb_urb_context *)calloc(1, sizeof(*ctx));

	if (ctx == NULL) return NULL;
	if (pthread_mutex_init(&ctx->lock, NULL) != 0) {
		free(ctx);
		return NULL;
	}
	return ctx;
}

void usb_urb_context_destroy(usb_urb_context *ctx)
{
	int i;

	if (ctx == NULL) return;
	/* Owner contract: no transfer in flight. Locking anyway keeps the
	 * slot scan from racing a concurrent acquire on a lingering caller. */
	context_lock(ctx);
	for (i = 0; i < ctx->slot_count; i++) {
		struct urb_slot *slot = &ctx->slots[i];

		/* The kernel may still reference a poisoned slot's buffers. */
		if (slot->poisoned || slot->in_use) continue;
		slot_release_buffers(slot);
	}
	context_unlock(ctx);
	(void)pthread_mutex_destroy(&ctx->lock);
	free(ctx);
}

static int bulk_transfer_ctx_impl(usb_urb_context *ctx, int fd,
		unsigned char endpoint, void *buffer, int length,
		int timeout_ms, int *out_submitted,
		usb_urb_bounce_copy_fn copy, void *copy_user)
{
	struct urb_slot one_shot = { 0, 0, 0, 0 };
	struct urb_slot *slot = NULL;
	int pooled;
	int rc;

	if (out_submitted) *out_submitted = 0;
	if (fd < 0 || length <= 0 || length > USB_URB_MAX_TRANSFER)
		return -EINVAL;
	if (copy != NULL) {
		if (copy_user == NULL) return -EINVAL;
	} else if (buffer == NULL) {
		return -EINVAL;
	}

	if (ctx != NULL) context_lock(ctx);
	pooled = acquire_pooled_slot(ctx, &slot);
	if (!pooled) slot = &one_shot;
	rc = transfer_on_slot(fd, endpoint, buffer, length, timeout_ms,
			out_submitted, slot, pooled, copy, copy_user);
	if (pooled) release_pooled_slot(slot);
	if (ctx != NULL) context_unlock(ctx);
	return rc;
}

int usb_urb_bulk_transfer_ctx(usb_urb_context *ctx, int fd,
		unsigned char endpoint, void *buffer, int length,
		int timeout_ms, int *out_submitted)
{
	return bulk_transfer_ctx_impl(ctx, fd, endpoint, buffer, length,
			timeout_ms, out_submitted, NULL, NULL);
}

int usb_urb_bulk_transfer_ctx_bounce(usb_urb_context *ctx, int fd,
		unsigned char endpoint, int length, int timeout_ms,
		int *out_submitted, usb_urb_bounce_copy_fn copy, void *copy_user)
{
	return bulk_transfer_ctx_impl(ctx, fd, endpoint, NULL, length,
			timeout_ms, out_submitted, copy, copy_user);
}

int usb_urb_bulk_transfer(int fd, unsigned char endpoint, void *buffer,
		int length, int timeout_ms, int *out_submitted)
{
	usb_urb_context *ctx = usb_urb_context_create();
	int rc;

	if (ctx == NULL) return -ENOMEM;
	rc = usb_urb_bulk_transfer_ctx(ctx, fd, endpoint, buffer, length,
			timeout_ms, out_submitted);
	usb_urb_context_destroy(ctx);
	return rc;
}

int usb_urb_bulk_transfer_bounce(int fd, unsigned char endpoint, int length,
		int timeout_ms, int *out_submitted,
		usb_urb_bounce_copy_fn copy, void *copy_user)
{
	usb_urb_context *ctx = usb_urb_context_create();
	int rc;

	if (ctx == NULL) return -ENOMEM;
	rc = usb_urb_bulk_transfer_ctx_bounce(ctx, fd, endpoint, length,
			timeout_ms, out_submitted, copy, copy_user);
	usb_urb_context_destroy(ctx);
	return rc;
}

int usb_urb_reset_device(int fd)
{
	if (fd < 0) return -EINVAL;
	if (urb_ioctl(fd, (unsigned long)USBDEVFS_RESET, NULL) < 0)
		return -errno;
	return 0;
}
