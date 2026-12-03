/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * Minimal libudev surface for f3's libdevs.c on Bionic.
 *
 * f3_bridge never calls create_block_device()/create_file_device() USB-reset
 * helpers, but libdevs.c references udev in those functions, so the symbols
 * must resolve. The stubs fail closed: udev_new() returns NULL and every
 * monitor/device helper returns NULL or -1. They are only reachable if a
 * caller bypasses the bridge and asks libdevs for a path-based device.
 */
#ifndef USB_MULTITOOL_F3_COMPAT_LIBUDEV_H
#define USB_MULTITOOL_F3_COMPAT_LIBUDEV_H

#include <sys/types.h>

#ifdef __cplusplus
extern "C" {
#endif

struct udev;
struct udev_device;
struct udev_monitor;

struct udev *udev_new(void);
struct udev *udev_unref(struct udev *udev);

struct udev_device *udev_device_new_from_devnum(struct udev *udev,
		char type, dev_t devnum);
struct udev_device *udev_device_ref(struct udev_device *udev_device);
struct udev_device *udev_device_unref(struct udev_device *udev_device);
struct udev_device *udev_device_get_parent_with_subsystem_devtype(
		struct udev_device *udev_device, const char *subsystem,
		const char *devtype);
const char *udev_device_get_sysattr_value(struct udev_device *udev_device,
		const char *sysattr);
const char *udev_device_get_property_value(struct udev_device *udev_device,
		const char *key);
const char *udev_device_get_action(struct udev_device *udev_device);
const char *udev_device_get_devnode(struct udev_device *udev_device);
const char *udev_device_get_subsystem(struct udev_device *udev_device);
const char *udev_device_get_devtype(struct udev_device *udev_device);

struct udev_monitor *udev_monitor_new_from_netlink(struct udev *udev,
		const char *name);
int udev_monitor_filter_add_match_subsystem_devtype(
		struct udev_monitor *udev_monitor, const char *subsystem,
		const char *devtype);
int udev_monitor_enable_receiving(struct udev_monitor *udev_monitor);
int udev_monitor_get_fd(struct udev_monitor *udev_monitor);
struct udev_device *udev_monitor_receive_device(
		struct udev_monitor *udev_monitor);
struct udev_monitor *udev_monitor_unref(struct udev_monitor *udev_monitor);

#ifdef __cplusplus
}
#endif

#endif /* USB_MULTITOOL_F3_COMPAT_LIBUDEV_H */
