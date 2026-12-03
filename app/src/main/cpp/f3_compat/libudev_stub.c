/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * Fail-closed libudev stubs for f3's libdevs.c. See libudev.h.
 * __progname is referenced by libdevs.c's error messages and is not exported
 * by Bionic; the app never relies on it beyond formatting a message.
 */
#include "libudev.h"

#include <stddef.h>

struct udev *udev_new(void) { return NULL; }

struct udev *udev_unref(struct udev *udev) { return udev; }

struct udev_device *udev_device_new_from_devnum(struct udev *udev, char type,
		dev_t devnum)
{
	(void)udev;
	(void)type;
	(void)devnum;
	return NULL;
}

struct udev_device *udev_device_ref(struct udev_device *udev_device)
{
	return udev_device;
}

struct udev_device *udev_device_unref(struct udev_device *udev_device)
{
	return udev_device;
}

struct udev_device *udev_device_get_parent_with_subsystem_devtype(
		struct udev_device *udev_device, const char *subsystem,
		const char *devtype)
{
	(void)udev_device;
	(void)subsystem;
	(void)devtype;
	return NULL;
}

const char *udev_device_get_sysattr_value(struct udev_device *udev_device,
		const char *sysattr)
{
	(void)udev_device;
	(void)sysattr;
	return NULL;
}

const char *udev_device_get_property_value(struct udev_device *udev_device,
		const char *key)
{
	(void)udev_device;
	(void)key;
	return NULL;
}

const char *udev_device_get_action(struct udev_device *udev_device)
{
	(void)udev_device;
	return NULL;
}

const char *udev_device_get_devnode(struct udev_device *udev_device)
{
	(void)udev_device;
	return NULL;
}

const char *udev_device_get_subsystem(struct udev_device *udev_device)
{
	(void)udev_device;
	return NULL;
}

const char *udev_device_get_devtype(struct udev_device *udev_device)
{
	(void)udev_device;
	return NULL;
}

struct udev_monitor *udev_monitor_new_from_netlink(struct udev *udev,
		const char *name)
{
	(void)udev;
	(void)name;
	return NULL;
}

int udev_monitor_filter_add_match_subsystem_devtype(
		struct udev_monitor *udev_monitor, const char *subsystem,
		const char *devtype)
{
	(void)udev_monitor;
	(void)subsystem;
	(void)devtype;
	return -1;
}

int udev_monitor_enable_receiving(struct udev_monitor *udev_monitor)
{
	(void)udev_monitor;
	return -1;
}

int udev_monitor_get_fd(struct udev_monitor *udev_monitor)
{
	(void)udev_monitor;
	return -1;
}

struct udev_device *udev_monitor_receive_device(
		struct udev_monitor *udev_monitor)
{
	(void)udev_monitor;
	return NULL;
}

struct udev_monitor *udev_monitor_unref(struct udev_monitor *udev_monitor)
{
	return udev_monitor;
}

const char *__progname = "usb-multitool";
