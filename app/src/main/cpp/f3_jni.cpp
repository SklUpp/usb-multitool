/* SPDX-License-Identifier: GPL-3.0-or-later */
/*
 * JNI facade for the f3 probe bridge. BlockDevice callbacks are exposed to
 * f3 through usb_block_register(), so f3_bridge.c only sees relative LBAs.
 */
#include <jni.h>

#include <cerrno>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>

#include "f3_bridge.h"
#include "jni_thread_env.h"
#include "usb_block.h"

namespace {

using usb_jni::env_for;

struct HandleRec {
	JavaVM *jvm = nullptr;
	jobject device = nullptr; /* global ref to usb.device.BlockDevice */
	uint32_t sector_size = 0;
};

struct JniCallbacks {
	JavaVM *jvm = nullptr;
	jobject callbacks = nullptr; /* local ref, valid for the probe call */
};

jmethodID g_read_mid = nullptr;
jmethodID g_write_mid = nullptr;
jmethodID g_sync_mid = nullptr;
jmethodID g_cb_reset_mid = nullptr;
jmethodID g_cb_cancelled_mid = nullptr;
jmethodID g_cb_progress_mid = nullptr;
std::mutex g_cache_mu;

int ensure_method_cache(JNIEnv *env, jobject callbacks)
{
	std::lock_guard<std::mutex> lock(g_cache_mu);

	if (g_read_mid && g_cb_reset_mid)
		return 0;

	jclass dev_cls = env->FindClass("usb/device/BlockDevice");
	if (!dev_cls) goto clear;
	g_read_mid = env->GetMethodID(dev_cls, "read",
			"(JLjava/nio/ByteBuffer;)V");
	g_write_mid = env->GetMethodID(dev_cls, "write",
			"(JLjava/nio/ByteBuffer;)V");
	g_sync_mid = env->GetMethodID(dev_cls, "sync", "()V");
	env->DeleteLocalRef(dev_cls);
	if (env->ExceptionCheck() || !g_read_mid || !g_write_mid || !g_sync_mid)
		goto clear;

	{
		jclass cb_cls = env->GetObjectClass(callbacks);
		if (!cb_cls) goto clear;
		g_cb_reset_mid = env->GetMethodID(cb_cls, "reset", "()Z");
		g_cb_cancelled_mid = env->GetMethodID(cb_cls, "cancelled", "()Z");
		g_cb_progress_mid = env->GetMethodID(cb_cls, "progress", "(JJ)V");
		env->DeleteLocalRef(cb_cls);
	}
	if (env->ExceptionCheck() || !g_cb_reset_mid || !g_cb_cancelled_mid ||
			!g_cb_progress_mid)
		goto clear;
	return 0;

clear:
	if (env->ExceptionCheck())
		env->ExceptionClear();
	g_read_mid = g_write_mid = g_sync_mid = nullptr;
	g_cb_reset_mid = g_cb_cancelled_mid = g_cb_progress_mid = nullptr;
	return -ENOENT;
}

int java_io(void *ctx, int writing, uint64_t lba, void *buf,
		const void *cbuf, uint32_t sectors)
{
	HandleRec *h = static_cast<HandleRec *>(ctx);
	JNIEnv *env = env_for(h->jvm);
	if (!env)
		return -EIO;

	const size_t bytes =
		static_cast<size_t>(sectors) * static_cast<size_t>(h->sector_size);
	if (bytes == 0)
		return 0;
	if (bytes > static_cast<size_t>(INT32_MAX))
		return -EINVAL;

	void *address = writing ? const_cast<void *>(cbuf) : buf;
	jobject bb = env->NewDirectByteBuffer(address, static_cast<jlong>(bytes));
	if (!bb) {
		if (env->ExceptionCheck())
			env->ExceptionClear();
		return -EIO;
	}
	if (writing)
		env->CallVoidMethod(h->device, g_write_mid, static_cast<jlong>(lba),
				    bb);
	else
		env->CallVoidMethod(h->device, g_read_mid, static_cast<jlong>(lba),
				    bb);
	env->DeleteLocalRef(bb);
	if (env->ExceptionCheck()) {
		env->ExceptionClear();
		return -EIO;
	}
	return 0;
}

int java_read(void *ctx, uint64_t lba, void *buf, uint32_t sectors)
{
	return java_io(ctx, 0, lba, buf, nullptr, sectors);
}

int java_write(void *ctx, uint64_t lba, const void *buf, uint32_t sectors)
{
	return java_io(ctx, 1, lba, nullptr, buf, sectors);
}

int java_sync(void *ctx)
{
	HandleRec *h = static_cast<HandleRec *>(ctx);
	JNIEnv *env = env_for(h->jvm);
	if (!env)
		return -EIO;
	env->CallVoidMethod(h->device, g_sync_mid);
	if (env->ExceptionCheck()) {
		env->ExceptionClear();
		return -EIO;
	}
	return 0;
}

int cb_reset(void *ctx)
{
	JniCallbacks *c = static_cast<JniCallbacks *>(ctx);
	JNIEnv *env = env_for(c->jvm);
	if (!env)
		return -EIO;
	jboolean ok = env->CallBooleanMethod(c->callbacks, g_cb_reset_mid);
	if (env->ExceptionCheck()) {
		env->ExceptionClear();
		return -EIO;
	}
	return ok ? 0 : -EIO;
}

int cb_cancelled(void *ctx)
{
	JniCallbacks *c = static_cast<JniCallbacks *>(ctx);
	JNIEnv *env = env_for(c->jvm);
	if (!env)
		return 1;
	jboolean cancelled =
		env->CallBooleanMethod(c->callbacks, g_cb_cancelled_mid);
	if (env->ExceptionCheck()) {
		env->ExceptionClear();
		return 1;
	}
	return cancelled ? 1 : 0;
}

void cb_progress(void *ctx, uint64_t done, uint64_t total)
{
	JniCallbacks *c = static_cast<JniCallbacks *>(ctx);
	JNIEnv *env = env_for(c->jvm);
	if (!env)
		return;
	env->CallVoidMethod(c->callbacks, g_cb_progress_mid,
			    static_cast<jlong>(done), static_cast<jlong>(total));
	if (env->ExceptionCheck())
		env->ExceptionClear();
}

} // namespace

extern "C" JNIEXPORT jlongArray JNICALL
Java_usb_fs_F3ProbeNative_nativeProbe(JNIEnv *env, jclass, jobject device,
				      jlong sectorSize, jlong sectorCount,
				      jobject callbacks, jstring cacheDir)
{
	if (!device || !callbacks || sectorSize <= 0 || sectorCount <= 0)
		return nullptr;
	if (ensure_method_cache(env, callbacks) != 0)
		return nullptr;

	JavaVM *vm = nullptr;
	if (env->GetJavaVM(&vm) != JNI_OK)
		return nullptr;

	HandleRec rec;
	rec.jvm = vm;
	rec.device = env->NewGlobalRef(device);
	rec.sector_size = static_cast<uint32_t>(sectorSize);
	if (!rec.device)
		return nullptr;

	UsbBlockOps ops{};
	ops.read = java_read;
	ops.write = java_write;
	ops.sync = java_sync;
	ops.ctx = &rec;
	ops.sector_size = rec.sector_size;
	ops.sector_count = static_cast<uint64_t>(sectorCount);
	const uint64_t handle = usb_block_register(&ops);
	if (handle == 0) {
		env->DeleteGlobalRef(rec.device);
		return nullptr;
	}

	JniCallbacks jc;
	jc.jvm = vm;
	jc.callbacks = callbacks;
	struct f3_probe_callbacks cb;
	memset(&cb, 0, sizeof(cb));
	cb.reset = cb_reset;
	cb.reset_ctx = &jc;
	cb.cancelled = cb_cancelled;
	cb.cancel_ctx = &jc;
	cb.progress = cb_progress;
	cb.progress_ctx = &jc;

	std::string cache_storage;
	const char *cache_path = nullptr;
	if (cacheDir) {
		const char *chars = env->GetStringUTFChars(cacheDir, nullptr);

		if (chars) {
			cache_storage.assign(chars);
			env->ReleaseStringUTFChars(cacheDir, chars);
			cache_path = cache_storage.c_str();
		} else if (env->ExceptionCheck()) {
			/* Optional spill directory; continue without it. */
			env->ExceptionClear();
		}
	}

	struct f3_probe_result result;
	memset(&result, 0, sizeof(result));
	const int rc = f3_probe_run(handle, static_cast<uint64_t>(sectorSize),
				    static_cast<uint64_t>(sectorCount), &cb,
				    cache_path, &result);
	usb_block_unregister(handle);
	env->DeleteGlobalRef(rec.device);
	if (rc != F3_PROBE_OK && result.status == F3_PROBE_OK)
		result.status = rc;

	jlongArray out;
	if (result.status != F3_PROBE_OK) {
		out = env->NewLongArray(2);
		if (!out)
			return nullptr;
		jlong values[2] = {
			static_cast<jlong>(result.status),
			result.restored_ok ? 1 : 0,
		};
		env->SetLongArrayRegion(out, 0, 2, values);
	} else {
		out = env->NewLongArray(8);
		if (!out)
			return nullptr;
		jlong values[8] = {
			0,
			static_cast<jlong>(result.fake_type),
			static_cast<jlong>(result.real_size_byte),
			static_cast<jlong>(result.announced_size_byte),
			static_cast<jlong>(result.wrap),
			static_cast<jlong>(result.cache_size_byte),
			static_cast<jlong>(result.block_order),
			result.restored_ok ? 1 : 0,
		};
		env->SetLongArrayRegion(out, 0, 8, values);
	}
	if (env->ExceptionCheck()) {
		env->DeleteLocalRef(out);
		return nullptr;
	}
	return out;
}
