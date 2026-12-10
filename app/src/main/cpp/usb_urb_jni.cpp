/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * JNI bridge for usb_urb_bulk_transfer. The Kotlin caller passes a direct
 * ByteBuffer; the native URB layer copies it into a bounce buffer so a late
 * kernel completion can never touch the Java heap or a reused direct buffer.
 */
#include <jni.h>

#include <errno.h>
#include <stdint.h>

#include "usb_urb.h"

extern "C" JNIEXPORT jlong JNICALL
Java_usb_device_NativeUsbUrb_nativeCreateContext(JNIEnv *, jclass)
{
	return (jlong)(intptr_t)usb_urb_context_create();
}

extern "C" JNIEXPORT void JNICALL
Java_usb_device_NativeUsbUrb_nativeDestroyContext(JNIEnv *, jclass,
		jlong context)
{
	usb_urb_context_destroy((usb_urb_context *)(intptr_t)context);
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_device_NativeUsbUrb_nativeBulkTransferPooled(
	JNIEnv *env,
	jclass,
	jlong context,
	jint fd,
	jint endpoint,
	jobject buffer,
	jint length,
	jint timeout_ms,
	jintArray out_submitted)
{
	void *address;
	jlong capacity;
	jint submitted = 0;
	int rc;

	if (buffer == nullptr || out_submitted == nullptr)
		return -EINVAL;
	if (env->GetArrayLength(out_submitted) < 1)
		return -EINVAL;
	address = env->GetDirectBufferAddress(buffer);
	if (address == nullptr) return -EFAULT;
	capacity = env->GetDirectBufferCapacity(buffer);
	if (capacity < (jlong)length) return -EINVAL;
	rc = usb_urb_bulk_transfer_ctx(
			(usb_urb_context *)(intptr_t)context, fd,
			(unsigned char)endpoint, address, (int)length,
			(int)timeout_ms, (int *)&submitted);
	env->SetIntArrayRegion(out_submitted, 0, 1, &submitted);
	return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_device_NativeUsbUrb_nativeBulkTransfer(
	JNIEnv *env,
	jclass,
	jint fd,
	jint endpoint,
	jobject buffer,
	jint length,
	jint timeout_ms,
	jintArray out_submitted)
{
	void *address;
	jlong capacity;
	jint submitted = 0;
	int rc;

	if (buffer == nullptr || out_submitted == nullptr)
		return -EINVAL;
	if (env->GetArrayLength(out_submitted) < 1)
		return -EINVAL;
	address = env->GetDirectBufferAddress(buffer);
	if (address == nullptr) return -EFAULT;
	capacity = env->GetDirectBufferCapacity(buffer);
	if (capacity < (jlong)length) return -EINVAL;
	rc = usb_urb_bulk_transfer(fd, (unsigned char)endpoint, address,
			(int)length, (int)timeout_ms, (int *)&submitted);
	env->SetIntArrayRegion(out_submitted, 0, 1, &submitted);
	return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_device_NativeUsbUrb_nativeResetDevice(JNIEnv *, jclass, jint fd)
{
	return usb_urb_reset_device(fd);
}
