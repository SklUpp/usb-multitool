/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * Minimal GNU argp shim for Android Bionic.
 *
 * f3's libutils.c only passes struct argp_state through to argp_error(); the
 * probe path never parses CLI options, so an empty state and a no-op error
 * sink are sufficient. This header must precede the system include path for
 * f3 sources only.
 */
#ifndef USB_MULTITOOL_F3_COMPAT_ARGP_H
#define USB_MULTITOOL_F3_COMPAT_ARGP_H
#include <stdio.h>

#ifdef __cplusplus
extern "C" {
#endif

struct argp_state {
	void *input;
};

/*
 * GNU argp prints and exits. The app never calls arg_to_ll_bytes(), so this
 * stub is unreachable; it exists to satisfy the libutils.c symbol.
 */
static inline void argp_error(const struct argp_state *state,
		const char *fmt, ...)
{
	(void)state;
	(void)fmt;
}

#ifdef __cplusplus
}
#endif

#endif /* USB_MULTITOOL_F3_COMPAT_ARGP_H */
