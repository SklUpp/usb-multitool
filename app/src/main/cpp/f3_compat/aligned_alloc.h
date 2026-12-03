/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * Host/older-Bionic shim for f3's aligned_alloc() use. The app targets API 28
 * (where Bionic provides it); Termux's host clang targets API 24, so local
 * host tests need the posix_memalign fallback. Not used by the app build.
 */
#ifndef USB_MULTITOOL_F3_COMPAT_ALIGNED_ALLOC_H
#define USB_MULTITOOL_F3_COMPAT_ALIGNED_ALLOC_H

#if defined(__ANDROID__) && defined(__ANDROID_API__) && (__ANDROID_API__ < 28)
#include <stdlib.h>

static inline void *f3_aligned_alloc(size_t alignment, size_t size)
{
	void *ptr = NULL;

	if (posix_memalign(&ptr, alignment, size) != 0)
		return NULL;
	return ptr;
}

#define aligned_alloc f3_aligned_alloc
#endif

#endif /* USB_MULTITOOL_F3_COMPAT_ALIGNED_ALLOC_H */
