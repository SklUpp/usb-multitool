/* SPDX-License-Identifier: GPL-2.0-or-later */
#include <errno.h>
#ifndef EUCLEAN
#define EUCLEAN 117
#endif

#include <jni.h>
#include <cerrno>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <new>
#include <string>
#include <vector>

#include "ext_name_utf8.h"
#include "jni_thread_env.h"
#include "ntfs_engine.h"
#include "usb_block.h"

namespace {

struct JniBlockDevice {
    JavaVM *jvm = nullptr;
    jobject device = nullptr;
    jmethodID readMid = nullptr;
    jmethodID writeMid = nullptr;
    jmethodID syncMid = nullptr;
    uint32_t sector_size = 0;
    uint64_t sector_count = 0;
    UsbBlockOps ops{};
};

struct MountedVolumeWrapper {
    uint64_t vol_handle = 0;
    uint64_t block_handle = 0;
    JniBlockDevice *block_dev = nullptr;
};

using usb_jni::env_for;

int jni_read(void *ctx, uint64_t lba, void *buf, uint32_t sectors)
{
    auto *dev = static_cast<JniBlockDevice *>(ctx);
    JNIEnv *env = env_for(dev->jvm);
    if (!env) return -1;

    jlong bytes = static_cast<jlong>(sectors) * dev->sector_size;
    jobject directBuf = env->NewDirectByteBuffer(buf, bytes);
    if (!directBuf) return -1;

    env->CallVoidMethod(dev->device, dev->readMid, static_cast<jlong>(lba), directBuf);
    env->DeleteLocalRef(directBuf);

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return 0;
}

int jni_write(void *ctx, uint64_t lba, const void *buf, uint32_t sectors)
{
    auto *dev = static_cast<JniBlockDevice *>(ctx);
    JNIEnv *env = env_for(dev->jvm);
    if (!env) return -1;

    jlong bytes = static_cast<jlong>(sectors) * dev->sector_size;
    jobject directBuf = env->NewDirectByteBuffer(const_cast<void *>(buf), bytes);
    if (!directBuf) return -1;

    env->CallVoidMethod(dev->device, dev->writeMid, static_cast<jlong>(lba), directBuf);
    env->DeleteLocalRef(directBuf);

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return 0;
}

int jni_sync(void *ctx)
{
    auto *dev = static_cast<JniBlockDevice *>(ctx);
    JNIEnv *env = env_for(dev->jvm);
    if (!env) return -1;

    env->CallVoidMethod(dev->device, dev->syncMid);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return 0;
}

JniBlockDevice *create_block_device(JNIEnv *env, jobject device, jint sectorSize, jlong sectorCount)
{
    if (!device || sectorSize < 512 || sectorSize > 4096 || sectorCount <= 0) return nullptr;

    JavaVM *jvm = nullptr;
    if (env->GetJavaVM(&jvm) != 0 || !jvm) return nullptr;

    jclass cls = env->GetObjectClass(device);
    if (!cls) return nullptr;
    jmethodID readMid = env->GetMethodID(cls, "read", "(JLjava/nio/ByteBuffer;)V");
    jmethodID writeMid = env->GetMethodID(cls, "write", "(JLjava/nio/ByteBuffer;)V");
    jmethodID syncMid = env->GetMethodID(cls, "sync", "()V");
    env->DeleteLocalRef(cls);

    if (!readMid || !writeMid || !syncMid) {
        return nullptr;
    }

    jobject devGlobal = env->NewGlobalRef(device);
    if (!devGlobal) return nullptr;

    auto *bdev = new JniBlockDevice();
    bdev->jvm = jvm;
    bdev->device = devGlobal;
    bdev->readMid = readMid;
    bdev->writeMid = writeMid;
    bdev->syncMid = syncMid;
    bdev->sector_size = static_cast<uint32_t>(sectorSize);
    bdev->sector_count = static_cast<uint64_t>(sectorCount);

    bdev->ops.ctx = bdev;
    bdev->ops.read = jni_read;
    bdev->ops.write = jni_write;
    bdev->ops.sync = jni_sync;
    bdev->ops.sector_size = bdev->sector_size;
    bdev->ops.sector_count = bdev->sector_count;

    return bdev;
}

void destroy_block_device(JNIEnv *env, JniBlockDevice *bdev)
{
    if (!bdev) return;
    if (bdev->device && env) {
        env->DeleteGlobalRef(bdev->device);
    }
    delete bdev;
}

void throw_ntfs(JNIEnv *env, const char *msg);

/* GetStringUTFChars yields modified UTF-8: an astral character becomes two surrogate
 * code units encoded as separate 3-byte sequences, which a standard UTF-8 decoder
 * (ntfs-3g's ntfs_mbstoucs) rejects. Convert Java UTF-16 to standard UTF-8 for both
 * labels and filesystem paths so list/stat/read/write/rename agree on non-BMP names.
 * Unpaired surrogates and embedded NULs fail closed. */
bool jstring_to_utf8(JNIEnv *env, jstring js, std::string &out)
{
    out.clear();
    if (!js) return true;
    const jchar *chars = env->GetStringChars(js, nullptr);
    if (!chars) return false;
    const jsize len = env->GetStringLength(js);
    std::string buffer(static_cast<size_t>(len) * 3 + 1, '\0');
    int rc = ntfs_label_from_utf16(reinterpret_cast<const uint16_t *>(chars),
                                   static_cast<size_t>(len), &buffer[0], buffer.size());
    env->ReleaseStringChars(js, chars);
    if (rc != 0) return false;
    out = buffer.c_str();
    return true;
}

/* Path helper: standard UTF-8 or pending NtfsException. Callers must return on false. */
bool path_from_jstring(JNIEnv *env, jstring js, std::string &out)
{
    if (jstring_to_utf8(env, js, out)) return true;
    throw_ntfs(env, "invalid path encoding");
    return false;
}

/* ASCII confirmation tokens only; modified UTF-8 is fine for these literals. */
std::string jstring_to_string(JNIEnv *env, jstring js)
{
    if (!js) return "";
    const char *p = env->GetStringUTFChars(js, nullptr);
    std::string s = p ? p : "";
    if (p) env->ReleaseStringUTFChars(js, p);
    return s;
}

/* ntfs_ucstombs emits standard UTF-8, while NewStringUTF expects modified UTF-8,
 * which cannot carry the 4-byte sequences used by astral names. Decode to UTF-16
 * instead. Strict RFC 3629: malformed bytes and lone surrogates fail closed
 * (matching EXT) so a bad on-disk name cannot alias another entry. */
bool utf8_to_utf16(const char *s, std::u16string &out)
{
    out.clear();
    if (!s) return true;
    std::vector<uint16_t> units(std::strlen(s) + 1);
    size_t len = 0;
    if (!ext_utf8_to_utf16_strict(s, units.data(), units.size(), &len)) return false;
    out.reserve(len);
    for (size_t i = 0; i < len; i++) out.push_back(static_cast<char16_t>(units[i]));
    return true;
}

constexpr jint kMaxNtfsReadLength = 16 * 1024 * 1024; // 16 MiB (matches MAX_NTFS_IO_BYTES)

void throw_ntfs(JNIEnv *env, const char *msg)
{
    jclass exCls = env->FindClass("usb/fs/NtfsException");
    if (exCls) {
        env->ThrowNew(exCls, msg);
        env->DeleteLocalRef(exCls);
    }
}

void throw_file_exists(JNIEnv *env, const char *msg)
{
    jclass exCls = env->FindClass("usb/fs/FileExistsException");
    if (exCls) {
        env->ThrowNew(exCls, msg);
        env->DeleteLocalRef(exCls);
        return;
    }
    if (env->ExceptionCheck()) env->ExceptionClear();
    throw_ntfs(env, msg);
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_usb_fs_NtfsFs_nativeMount(JNIEnv *env, jclass, jobject device,
                               jint sectorSize, jlong sectorCount, jboolean readOnly,
                               jintArray outErrno)
try
{
    auto set_err = [&](int e) {
        if (outErrno) {
            jint v = e;
            env->SetIntArrayRegion(outErrno, 0, 1, &v);
        }
    };

    JniBlockDevice *bdev = create_block_device(env, device, sectorSize, sectorCount);
    if (!bdev) {
        set_err(EINVAL);
        return 0;
    }

    uint64_t bhandle = usb_block_register(&bdev->ops);
    if (bhandle == 0) {
        destroy_block_device(env, bdev);
        set_err(ENOMEM);
        return 0;
    }
    errno = 0;
    uint64_t vol_handle = ntfs_engine_mount(bhandle, readOnly != JNI_FALSE);
    if (vol_handle == 0) {
        int e = errno;
        usb_block_unregister(bhandle);
        destroy_block_device(env, bdev);
        set_err(e != 0 ? e : EIO);
        return 0;
    }

    set_err(0);
    auto *wrapper = new (std::nothrow) MountedVolumeWrapper();
    if (!wrapper) {
        ntfs_engine_close(vol_handle);
        usb_block_unregister(bhandle);
        destroy_block_device(env, bdev);
        set_err(ENOMEM);
        return 0;
    }
    wrapper->vol_handle = vol_handle;
    wrapper->block_handle = bhandle;
    wrapper->block_dev = bdev;
    return reinterpret_cast<jlong>(wrapper);
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return 0;
}


JNIEXPORT jint JNICALL
Java_usb_fs_NtfsFs_nativeClose(JNIEnv *env, jclass, jlong handle)
try
{
    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper) return -1;

    int rc = ntfs_engine_close(wrapper->vol_handle);
    if (wrapper->block_handle != 0) {
        usb_block_unregister(wrapper->block_handle);
        wrapper->block_handle = 0;
    }
    if (wrapper->block_dev) {
        destroy_block_device(env, wrapper->block_dev);
        wrapper->block_dev = nullptr;
    }
    delete wrapper;
    return rc;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return -1;
}

JNIEXPORT jint JNICALL
Java_usb_fs_NtfsFs_nativeSync(JNIEnv *, jclass, jlong handle)
{
    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper) return -1;
    return ntfs_engine_sync(wrapper->vol_handle);
}

JNIEXPORT jobjectArray JNICALL
Java_usb_fs_NtfsFs_nativeList(JNIEnv *env, jclass, jlong handle, jstring path)
try
{
    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper) return nullptr;
    std::string p;
    if (!path_from_jstring(env, path, p)) return nullptr;
    NtfsDirEntry *entries = nullptr;
    size_t count = 0;

    int rc = ntfs_engine_list(wrapper->vol_handle, p.c_str(), &entries, &count);
    if (rc != 0) {
        jclass exCls = env->FindClass("usb/fs/NtfsException");
        if (exCls) {
            const char *msg = "directory listing failed";
            if (rc == -EOVERFLOW) msg = "directory listing exceeds the supported entry count";
            else if (rc == -EIO) msg = "directory listing failed: unreadable directory";
            else if (rc == -ENOENT) msg = "Path not found";
            else if (rc == -ENOTDIR) msg = "Not a directory";
            env->ThrowNew(exCls, msg);
        }
        return nullptr;
    }

    /* Engine-owned malloc array: free it on success and on any C++ throw. */
    std::unique_ptr<NtfsDirEntry, decltype(&std::free)> entriesGuard(entries, &std::free);

    jclass entryCls = env->FindClass("usb/fs/NtfsDirEntry");
    if (!entryCls) {
        return nullptr;
    }

    jmethodID ctor = env->GetMethodID(entryCls, "<init>", "(Ljava/lang/String;ZJ)V");
    if (!ctor) {
        return nullptr;
    }

    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(count), entryCls, nullptr);
    if (!arr) {
        return nullptr;
    }
    for (size_t i = 0; i < count; i++) {
        std::u16string u16;
        if (!utf8_to_utf16(entries[i].name, u16)) {
            env->DeleteLocalRef(arr);
            env->DeleteLocalRef(entryCls);
            throw_ntfs(env, "directory listing failed: invalid filename encoding");
            return nullptr;
        }
        jstring name = env->NewString(reinterpret_cast<const jchar *>(u16.data()),
                                      static_cast<jsize>(u16.size()));
        if (!name || env->ExceptionCheck()) {
            return nullptr;
        }
        jobject obj = env->NewObject(entryCls, ctor, name,
                                     static_cast<jboolean>(entries[i].is_directory),
                                     static_cast<jlong>(entries[i].size));
        env->DeleteLocalRef(name);
        if (!obj || env->ExceptionCheck()) {
            return nullptr;
        }
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), obj);
        env->DeleteLocalRef(obj);
    }
    return arr;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return nullptr;
}

JNIEXPORT jobject JNICALL
Java_usb_fs_NtfsFs_nativeStat(JNIEnv *env, jclass, jlong handle, jstring path,
                             jintArray outErrno)
try
{
    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper) {
        if (outErrno) {
            jint e = EINVAL;
            env->SetIntArrayRegion(outErrno, 0, 1, &e);
        }
        return nullptr;
    }
    std::string p;
    if (!path_from_jstring(env, path, p)) {
        if (outErrno) {
            jint e = EINVAL;
            env->SetIntArrayRegion(outErrno, 0, 1, &e);
        }
        return nullptr;
    }
    NtfsStat st{};
    int rc = ntfs_engine_stat(wrapper->vol_handle, p.c_str(), &st);
    if (rc != 0) {
        if (outErrno) {
            jint e = -rc;
            env->SetIntArrayRegion(outErrno, 0, 1, &e);
        }
        return nullptr;
    }
    if (outErrno) {
        jint e = 0;
        env->SetIntArrayRegion(outErrno, 0, 1, &e);
    }

    jclass statCls = env->FindClass("usb/fs/NtfsStat");
    if (!statCls) return nullptr;

    jmethodID ctor = env->GetMethodID(statCls, "<init>", "(JZ)V");
    if (!ctor) {
        env->DeleteLocalRef(statCls);
        return nullptr;
    }

    jobject obj = env->NewObject(statCls, ctor, static_cast<jlong>(st.size),
                          static_cast<jboolean>(st.is_directory));
    env->DeleteLocalRef(statCls);
    if (!obj || env->ExceptionCheck()) {
        if (obj) env->DeleteLocalRef(obj);
        return nullptr;
    }
    return obj;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return nullptr;
}

JNIEXPORT jbyteArray JNICALL
Java_usb_fs_NtfsFs_nativeRead(JNIEnv *env, jclass, jlong handle, jstring path,
                              jlong offset, jint length, jintArray outErrno)
try
{
    auto set_err = [&](int e) {
        if (outErrno) {
            jint v = e;
            env->SetIntArrayRegion(outErrno, 0, 1, &v);
        }
    };

    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper || length < 0 || length > kMaxNtfsReadLength) {
        set_err(EINVAL);
        if (length > kMaxNtfsReadLength) {
            throw_ntfs(env, "length exceeds maximum read size");
        }
        return nullptr;
    }
    std::string p;
    if (!path_from_jstring(env, path, p)) {
        set_err(EINVAL);
        return nullptr;
    }
    std::vector<uint8_t> buf(static_cast<size_t>(length));
    size_t out_read = 0;

    int rc = ntfs_engine_read(wrapper->vol_handle, p.c_str(), static_cast<uint64_t>(offset),
                              buf.data(), static_cast<size_t>(length), &out_read);
    if (rc != 0) {
        set_err(-rc);
        return nullptr;
    }

    set_err(0);
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(out_read));
    if (!arr) return nullptr;
    if (out_read > 0) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(out_read),
                                reinterpret_cast<const jbyte *>(buf.data()));
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(arr);
            return nullptr;
        }
    }
    return arr;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return nullptr;
}


JNIEXPORT jint JNICALL
Java_usb_fs_NtfsFs_nativeWrite(JNIEnv *env, jclass, jlong handle, jstring path,
                               jlong offset, jbyteArray data, jboolean create,
                               jboolean exclusiveCreate)
try
{
    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper || !data) return -1;
    std::string p;
    if (!path_from_jstring(env, path, p)) return -1;
    jsize len = env->GetArrayLength(data);
    std::vector<uint8_t> buf(static_cast<size_t>(len));
    env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte *>(buf.data()));
    if (env->ExceptionCheck()) return -1;

    size_t out_written = 0;
    int rc = ntfs_engine_write_exclusive(wrapper->vol_handle, p.c_str(),
                                         static_cast<uint64_t>(offset),
                                         buf.data(), static_cast<size_t>(len),
                                         create != JNI_FALSE,
                                         exclusiveCreate != JNI_FALSE,
                                         &out_written);
    if (rc != 0) {
        /* Never report a failed write as success: surface errno as an exception. */
        const bool exists = rc == -EEXIST;
        jclass exCls = env->FindClass(exists ? "usb/fs/FileExistsException"
                                             : "usb/fs/NtfsException");
        if (exCls) {
            env->ThrowNew(exCls, exists
                ? ("exclusive create failed, already exists: " + p).c_str()
                : (rc == NTFS_ENGINE_CLEANUP_FAILED
                ? ("exclusive create cleanup failed; file may remain: " + p).c_str()
                : (rc == -EROFS ? "write rejected: NTFS volume is mounted read-only"
                                : "write failed")));
            env->DeleteLocalRef(exCls);
        }
        return -1;
    }
    return static_cast<jint>(out_written);
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return -1;
}

JNIEXPORT jboolean JNICALL
Java_usb_fs_NtfsFs_nativeIsVolumeDirty(JNIEnv *env, jclass, jlong handle)
try
{
    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper) {
        throw_ntfs(env, "dirty query failed: bad handle");
        return JNI_FALSE;
    }
    int rc = ntfs_engine_is_dirty(wrapper->vol_handle);
    if (rc < 0) {
        throw_ntfs(env, "dirty query failed");
        return JNI_FALSE;
    }
    return (rc == 1) ? JNI_TRUE : JNI_FALSE;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_usb_fs_NtfsFs_nativeUsage(JNIEnv *env, jclass, jlong handle, jlongArray out)
try
{
    auto *wrapper = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!wrapper) {
        throw_ntfs(env, "space query failed: bad handle");
        return JNI_FALSE;
    }
    if (!out || env->GetArrayLength(out) < 2) {
        throw_ntfs(env, "space query: output array too small");
        return JNI_FALSE;
    }
    uint64_t total = 0;
    uint64_t free_bytes = 0;
    int rc = ntfs_engine_usage(wrapper->vol_handle, &total, &free_bytes);
    if (rc != 0) {
        throw_ntfs(env, "space query failed");
        return JNI_FALSE;
    }
    jlong values[2] = { static_cast<jlong>(total), static_cast<jlong>(free_bytes) };
    env->SetLongArrayRegion(out, 0, 2, values);
    return JNI_TRUE;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_usb_fs_NtfsFs_nativeMkfs(JNIEnv *env, jclass, jobject device,
                              jint sectorSize, jlong sectorCount, jstring label)
try
{
    std::string volume_label;
    if (!jstring_to_utf8(env, label, volume_label)) return -EINVAL;

    JniBlockDevice *bdev = create_block_device(env, device, sectorSize, sectorCount);
    if (!bdev) return -EINVAL;

    uint64_t bhandle = usb_block_register(&bdev->ops);
    if (bhandle == 0) {
        destroy_block_device(env, bdev);
        return -ENOMEM;
    }
    int rc = ntfs_engine_mkfs(
        bhandle, volume_label.empty() ? nullptr : volume_label.c_str(), true);
    usb_block_unregister(bhandle);
    destroy_block_device(env, bdev);
    return rc;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return -1;
}

JNIEXPORT jstring JNICALL
Java_usb_fs_NtfsFs_nativeGetLabel(JNIEnv *env, jclass, jobject device,
                                  jint sectorSize, jlong sectorCount)
try
{
    JniBlockDevice *bdev = create_block_device(env, device, sectorSize, sectorCount);
    if (!bdev) return nullptr;

    char label[512];
    uint64_t bhandle = usb_block_register(&bdev->ops);
    if (bhandle == 0) {
        destroy_block_device(env, bdev);
        return nullptr;
    }
    int rc = ntfs_engine_get_label(bhandle, label, sizeof(label));
    usb_block_unregister(bhandle);
    destroy_block_device(env, bdev);
    if (rc != 0) {
        throw_ntfs(env, "NTFS volume label read failed");
        return nullptr;
    }
    std::u16string utf16;
    if (!utf8_to_utf16(label, utf16)) {
        throw_ntfs(env, "NTFS volume label encoding is invalid");
        return nullptr;
    }
    return env->NewString(
        utf16.empty() ? reinterpret_cast<const jchar *>(u"")
                      : reinterpret_cast<const jchar *>(utf16.data()),
        static_cast<jsize>(utf16.size()));
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return nullptr;
}

JNIEXPORT jint JNICALL
Java_usb_fs_NtfsFs_nativeSetLabel(JNIEnv *env, jclass, jobject device,
                                  jint sectorSize, jlong sectorCount, jstring label)
try
{
    std::string volume_label;
    if (!jstring_to_utf8(env, label, volume_label)) return -EINVAL;

    JniBlockDevice *bdev = create_block_device(env, device, sectorSize, sectorCount);
    if (!bdev) return -EINVAL;

    uint64_t bhandle = usb_block_register(&bdev->ops);
    if (bhandle == 0) {
        destroy_block_device(env, bdev);
        return -ENOMEM;
    }
    int rc = ntfs_engine_set_label(bhandle, volume_label.c_str());
    usb_block_unregister(bhandle);
    destroy_block_device(env, bdev);
    return rc;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return -1;
}
JNIEXPORT jboolean JNICALL
Java_usb_fs_NtfsFs_nativeCheckDirty(JNIEnv *env, jclass, jobject device,
                                    jint sectorSize, jlong sectorCount)
try
{
    JniBlockDevice *bdev = create_block_device(env, device, sectorSize, sectorCount);
    if (!bdev) {
        throw_ntfs(env, "dirty check failed: bad device");
        return JNI_FALSE;
    }

    uint64_t bhandle = usb_block_register(&bdev->ops);
    if (bhandle == 0) {
        destroy_block_device(env, bdev);
        throw_ntfs(env, "dirty check failed: registration failed");
        return JNI_FALSE;
    }
    int rc = ntfs_engine_check_dirty_dev(bhandle);
    usb_block_unregister(bhandle);
    destroy_block_device(env, bdev);
    if (rc < 0) {
        throw_ntfs(env, "dirty check failed: I/O or mount error");
        return JNI_FALSE;
    }
    return (rc == 1) ? JNI_TRUE : JNI_FALSE;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return JNI_FALSE;
}
JNIEXPORT jboolean JNICALL
Java_usb_fs_NtfsFs_nativeClearDirty(JNIEnv *env, jclass, jobject device,
                                    jint sectorSize, jlong sectorCount,
                                    jstring confirmationToken)
try
{
    JniBlockDevice *bdev = create_block_device(env, device, sectorSize, sectorCount);
    if (!bdev) {
        throw_ntfs(env, "clear dirty failed: bad device");
        return JNI_FALSE;
    }

    std::string token = jstring_to_string(env, confirmationToken);
    uint64_t bhandle = usb_block_register(&bdev->ops);
    if (bhandle == 0) {
        destroy_block_device(env, bdev);
        throw_ntfs(env, "clear dirty failed: registration failed");
        return JNI_FALSE;
    }
    int rc = ntfs_engine_clear_dirty(bhandle, token.c_str());
    usb_block_unregister(bhandle);
    destroy_block_device(env, bdev);
    if (rc < 0) {
        throw_ntfs(env, "clear dirty failed");
        return JNI_FALSE;
    }
    return (rc == 0) ? JNI_TRUE : JNI_FALSE;
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_usb_fs_NtfsFs_nativeMkdir(JNIEnv *env, jclass, jlong handle, jstring path)
try
{
    auto *w = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!w) {
        throw_ntfs(env, "mkdir failed: bad handle");
        return;
    }
    std::string p;
    if (!path_from_jstring(env, path, p)) return;
    int rc = ntfs_engine_mkdir(w->vol_handle, p.c_str());
    if (rc == -EEXIST) {
        std::string exists_msg = "mkdir failed, already exists: " + p;
        jclass exCls = env->FindClass("usb/fs/FileExistsException");
        if (exCls) {
            env->ThrowNew(exCls, exists_msg.c_str());
            env->DeleteLocalRef(exCls);
        } else {
            if (env->ExceptionCheck()) env->ExceptionClear();
            throw_ntfs(env, exists_msg.c_str());
        }
    } else if (rc != 0) {
        const char *msg = "mkdir failed";
        if (rc == -EROFS) msg = "Read-only NTFS volume";
        else if (rc == -ENOENT) msg = "Parent not found";
        else if (rc == -EPERM) msg = "Refusing to mutate NTFS metadata";
        throw_ntfs(env, msg);
    }

}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
}

JNIEXPORT void JNICALL
Java_usb_fs_NtfsFs_nativeDelete(JNIEnv *env, jclass, jlong handle, jstring path)
try
{
    auto *w = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!w) {
        throw_ntfs(env, "delete failed: bad handle");
        return;
    }
    std::string p;
    if (!path_from_jstring(env, path, p)) return;
    int rc = ntfs_engine_delete(w->vol_handle, p.c_str());
    if (rc != 0) {
        const char *msg = "delete failed";
        if (rc == -ENOENT) msg = "Path not found";
        else if (rc == -ENOTEMPTY) msg = "Directory not empty";
        else if (rc == -EROFS) msg = "Read-only NTFS volume";
        else if (rc == -EPERM) msg = "Refusing to mutate NTFS metadata";
        throw_ntfs(env, msg);
    }
}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
}

JNIEXPORT void JNICALL
Java_usb_fs_NtfsFs_nativeRename(JNIEnv *env, jclass, jlong handle, jstring from, jstring to)
try
{
    auto *w = reinterpret_cast<MountedVolumeWrapper *>(handle);
    if (!w) {
        throw_ntfs(env, "rename failed: bad handle");
        return;
    }
    std::string from_path;
    std::string to_path;
    if (!path_from_jstring(env, from, from_path) || !path_from_jstring(env, to, to_path)) return;
    int rc = ntfs_engine_rename(w->vol_handle, from_path.c_str(), to_path.c_str());
    if (rc == -EEXIST) {
        throw_file_exists(env, ("rename failed, destination exists: " + to_path).c_str());
    } else if (rc != 0) {
        const char *msg = "rename failed";
        if (rc == -ENOENT) msg = "Path not found";
        else if (rc == -EROFS) msg = "Read-only NTFS volume";
        else if (rc == -EXDEV) msg = "Cross-directory directory rename not supported";
        else if (rc == -EPERM) msg = "Refusing to mutate NTFS metadata";
        else if (rc == -EUCLEAN) msg = "Rename partial: both names may exist";
        throw_ntfs(env, msg);
    }

}
catch (...) {
    throw_ntfs(env, "native operation failed: out of memory");
}

} // extern "C"
