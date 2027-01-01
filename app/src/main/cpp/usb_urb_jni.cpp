/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * JNI bridge for usb_urb_bulk_transfer. Two buffer shapes are accepted:
 *  - direct ByteBuffer: its address is handed to the URB layer, which copies
 *    it into a bounce buffer so a late kernel completion can never touch a
 *    reused direct buffer;
 *  - heap ByteArray + offset: the bounce-copy hook moves bytes between the
 *    Java heap array and the slot bounce buffer (Get/SetByteArrayRegion)
 *    inside the URB core, so the kernel still only ever sees bounce memory
 *    and Kotlin needs no direct scratch buffer.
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

namespace {

struct HeapBounceCopy {
	JNIEnv *env;
	jbyteArray array;
	jint offset;
};

int heap_bounce_copy(void *user, unsigned char *bounce, int length, int is_in)
{
	auto *copy = static_cast<HeapBounceCopy *>(user);

	if (length <= 0) return 0;
	if (is_in) {
		copy->env->SetByteArrayRegion(copy->array, copy->offset, length,
				reinterpret_cast<const jbyte *>(bounce));
	} else {
		copy->env->GetByteArrayRegion(copy->array, copy->offset, length,
				reinterpret_cast<jbyte *>(bounce));
	}
	if (copy->env->ExceptionCheck()) {
		copy->env->ExceptionClear();
		return EFAULT;
	}
	return 0;
}

jint bulk_transfer_heap_impl(JNIEnv *env, usb_urb_context *context, jint fd,
		jint endpoint, jbyteArray array, jint offset, jint length,
		jint timeout_ms, jintArray out_submitted)
{
	HeapBounceCopy copy{env, array, offset};
	jint submitted = 0;
	int rc;

	if (array == nullptr || out_submitted == nullptr) return -EINVAL;
	if (env->GetArrayLength(out_submitted) < 1) return -EINVAL;
	if (offset < 0 || length <= 0) return -EINVAL;
	if ((jlong)offset + (jlong)length > (jlong)env->GetArrayLength(array))
		return -EINVAL;
	rc = usb_urb_bulk_transfer_ctx_bounce(context, fd,
			(unsigned char)endpoint, (int)length, (int)timeout_ms,
			(int *)&submitted, heap_bounce_copy, &copy);
	env->SetIntArrayRegion(out_submitted, 0, 1, &submitted);
	return rc;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_usb_device_NativeUsbUrb_nativeBulkTransferHeapPooled(
	JNIEnv *env,
	jclass,
	jlong context,
	jint fd,
	jint endpoint,
	jbyteArray array,
	jint offset,
	jint length,
	jint timeout_ms,
	jintArray out_submitted)
{
	return bulk_transfer_heap_impl(env,
			(usb_urb_context *)(intptr_t)context, fd, endpoint, array,
			offset, length, timeout_ms, out_submitted);
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_device_NativeUsbUrb_nativeBulkTransferHeap(
	JNIEnv *env,
	jclass,
	jint fd,
	jint endpoint,
	jbyteArray array,
	jint offset,
	jint length,
	jint timeout_ms,
	jintArray out_submitted)
{
	return bulk_transfer_heap_impl(env, nullptr, fd, endpoint, array,
			offset, length, timeout_ms, out_submitted);
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_device_NativeUsbUrb_nativeResetDevice(JNIEnv *, jclass, jint fd)
{
	return usb_urb_reset_device(fd);
}
