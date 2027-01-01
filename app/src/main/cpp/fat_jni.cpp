#include <jni.h>

#include <cerrno>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#include "ff.h"

#include "fat_engine.h"
#include "jni_thread_env.h"
#include "usb_block.h"

namespace {

struct JniBlockCtx {
	JavaVM *jvm = nullptr;
	jobject callback = nullptr; /* global ref to BlockCallback */
	jmethodID readMid = nullptr;
	jmethodID writeMid = nullptr;
	jmethodID syncMid = nullptr;
	jbyteArray scratch = nullptr; /* global ref, reused across sector I/O */
	jsize scratch_len = 0;
	uint32_t sector_size = 0;
	uint64_t sector_count = 0;
	UsbBlockOps ops{};
};

using usb_jni::env_for;

jbyteArray scratch_for(JNIEnv *env, JniBlockCtx *c, jlong bytes)
{
	if (bytes <= 0 || bytes > INT32_MAX) return nullptr;
	jsize len = static_cast<jsize>(bytes);
	if (!c->scratch || c->scratch_len < len) {
		jbyteArray local = env->NewByteArray(len);
		if (!local) return nullptr;
		jbyteArray global = reinterpret_cast<jbyteArray>(env->NewGlobalRef(local));
		env->DeleteLocalRef(local);
		if (!global) return nullptr;
		if (c->scratch) env->DeleteGlobalRef(c->scratch);
		c->scratch = global;
		c->scratch_len = len;
	}
	return c->scratch;
}

int jni_read(void *ctx, uint64_t lba, void *buf, uint32_t sectors)
{
	auto *c = static_cast<JniBlockCtx *>(ctx);
	JNIEnv *env = env_for(c->jvm);
	if (!env) return -1;
	const jlong bytes = static_cast<jlong>(sectors) * c->sector_size;
	jbyteArray arr = scratch_for(env, c, bytes);
	if (!arr) return -1;
	jint rc = env->CallIntMethod(c->callback, c->readMid, static_cast<jlong>(lba),
				     arr, static_cast<jint>(bytes));
	if (env->ExceptionCheck() || rc != 0) {
		env->ExceptionClear();
		return -1;
	}
	env->GetByteArrayRegion(arr, 0, static_cast<jsize>(bytes), reinterpret_cast<jbyte *>(buf));
	if (env->ExceptionCheck()) {
		env->ExceptionClear();
		return -1;
	}
	return 0;
}

int jni_write(void *ctx, uint64_t lba, const void *buf, uint32_t sectors)
{
	auto *c = static_cast<JniBlockCtx *>(ctx);
	JNIEnv *env = env_for(c->jvm);
	if (!env) return -1;
	const jlong bytes = static_cast<jlong>(sectors) * c->sector_size;
	jbyteArray arr = scratch_for(env, c, bytes);
	if (!arr) return -1;
	env->SetByteArrayRegion(arr, 0, static_cast<jsize>(bytes),
				reinterpret_cast<const jbyte *>(buf));
	if (env->ExceptionCheck()) {
		env->ExceptionClear();
		return -1;
	}
	jint rc = env->CallIntMethod(c->callback, c->writeMid, static_cast<jlong>(lba),
				     arr, static_cast<jint>(bytes));
	if (env->ExceptionCheck() || rc != 0) {
		env->ExceptionClear();
		return -1;
	}
	return 0;
}

int jni_sync(void *ctx)
{
	auto *c = static_cast<JniBlockCtx *>(ctx);
	JNIEnv *env = env_for(c->jvm);
	if (!env) return -1;
	jint rc = env->CallIntMethod(c->callback, c->syncMid);
	if (env->ExceptionCheck() || rc != 0) {
		env->ExceptionClear();
		return -1;
	}
	return 0;
}

jstring to_jstring(JNIEnv *env, const char *s)
{
	if (!s) return env->NewString(nullptr, 0);
	std::vector<jchar> u16;
	const auto *p = reinterpret_cast<const uint8_t *>(s);
	while (*p) {
		uint32_t cp = 0;
		int need = 0;
		uint32_t min_value = 0;
		if (*p < 0x80) {
			cp = *p++;
		} else if ((*p & 0xE0) == 0xC0) {
			need = 1; cp = *p & 0x1F; min_value = 0x80;
		} else if ((*p & 0xF0) == 0xE0) {
			need = 2; cp = *p & 0x0F; min_value = 0x800;
		} else if ((*p & 0xF8) == 0xF0) {
			need = 3; cp = *p & 0x07; min_value = 0x10000;
		} else {
			/* Invalid lead byte: replacement char, consume one byte so
			 * distinct malformed names cannot alias a valid name. */
			u16.push_back(static_cast<jchar>(0xFFFD));
			p++;
			continue;
		}
		if (need > 0) {
			bool valid = true;
			for (int i = 1; i <= need; i++) {
				if (p[i] == 0 || (p[i] & 0xC0) != 0x80) { valid = false; break; }
			}
			if (!valid) {
				u16.push_back(static_cast<jchar>(0xFFFD));
				p++;
				continue;
			}
			for (int i = 1; i <= need; i++) cp = (cp << 6) | (p[i] & 0x3F);
			if (cp < min_value || cp > 0x10FFFF ||
					(cp >= 0xD800 && cp <= 0xDFFF)) {
				/* Byte-by-byte substitution: replace only the lead byte;
				 * each continuation byte is replaced on its own iteration. */
				u16.push_back(static_cast<jchar>(0xFFFD));
				p++;
				continue;
			}
			p += need + 1;
		}
		if (cp <= 0xFFFF) {
			u16.push_back(static_cast<jchar>(cp));
		} else {
			cp -= 0x10000;
			u16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
			u16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
		}
	}
	return env->NewString(u16.data(), static_cast<jsize>(u16.size()));
}

/* Java UTF-16 -> standard UTF-8. Returns false on embedded NUL or unpaired
 * surrogates: a NUL would silently truncate every C-string consumer and an
 * unpaired surrogate would encode as invalid CESU-8, so both fail closed. */
bool from_jstring(JNIEnv *env, jstring s, std::string &out)
{
	out.clear();
	if (!s) return true;
	jsize len = env->GetStringLength(s);
	const jchar *chars = env->GetStringChars(s, nullptr);
	if (!chars) return false;
	bool ok = true;
	for (jsize i = 0; i < len && ok; i++) {
		uint32_t cp = chars[i];
		if (cp == 0) { ok = false; break; }
		if (cp >= 0xD800 && cp <= 0xDBFF) {
			if (i + 1 >= len) { ok = false; break; }
			uint32_t low = chars[i + 1];
			if (low < 0xDC00 || low > 0xDFFF) { ok = false; break; }
			cp = 0x10000 + (((cp - 0xD800) << 10) | (low - 0xDC00));
			i++;
		} else if (cp >= 0xDC00 && cp <= 0xDFFF) {
			ok = false; break;
		}
		if (cp < 0x80) {
			out.push_back(static_cast<char>(cp));
		} else if (cp < 0x800) {
			out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
			out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
		} else if (cp < 0x10000) {
			out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
			out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
			out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
		} else {
			out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
			out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
			out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
			out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
		}
	}
	env->ReleaseStringChars(s, chars);
	if (!ok) out.clear();
	return ok;
}

constexpr jint kMaxFatReadLength = 8 * 1024 * 1024; // 8 MiB (matches MAX_FAT_EXT_IO_BYTES)

struct FatAllocJniCtx {
	JNIEnv *env = nullptr;
	jobject callbacks = nullptr;
	jmethodID cancelled_mid = nullptr;
	jmethodID progress_mid = nullptr;
	jthrowable pending = nullptr;
	int failed = 0;
};

int alloc_cancelled(void *ctx)
{
	auto *c = static_cast<FatAllocJniCtx *>(ctx);
	if (c->failed) return 1;
	jboolean value = c->env->CallBooleanMethod(c->callbacks, c->cancelled_mid);
	if (c->env->ExceptionCheck()) {
		c->pending = c->env->ExceptionOccurred();
		c->env->ExceptionClear();
		c->failed = 1;
		return 1;
	}
	return value == JNI_TRUE;
}

void alloc_progress(void *ctx, uint64_t done, uint64_t total)
{
	auto *c = static_cast<FatAllocJniCtx *>(ctx);
	if (c->failed) return;
	c->env->CallVoidMethod(c->callbacks, c->progress_mid,
			       static_cast<jlong>(done), static_cast<jlong>(total));
	if (c->env->ExceptionCheck()) {
		c->pending = c->env->ExceptionOccurred();
		c->env->ExceptionClear();
		c->failed = 1;
	}
}

void throw_fat(JNIEnv *env, const char *cls, const char *msg)
{
	jclass c = env->FindClass(cls);
	if (c) {
		env->ThrowNew(c, msg);
		env->DeleteLocalRef(c);
	}
}

/* Convert a Java string or fail with IllegalArgumentException (NUL/unpaired surrogate). */
bool jstring_or_throw(JNIEnv *env, jstring s, std::string &out)
{
	if (from_jstring(env, s, out)) return true;
	if (env->ExceptionCheck()) return false;
	throw_fat(env, "java/lang/IllegalArgumentException",
		  "string contains NUL or unpaired surrogate");
	return false;
}

void note_cleanup_suppressed(JNIEnv *env, jthrowable pending, const char *msg)
{
	jclass tcls = env->FindClass("java/lang/Throwable");
	jclass fcls = env->FindClass("usb/fs/FatFsException");
	if (!tcls || !fcls) {
		if (env->ExceptionCheck()) env->ExceptionClear();
		return;
	}
	jmethodID add = env->GetMethodID(tcls, "addSuppressed",
					 "(Ljava/lang/Throwable;)V");
	jmethodID ctor = env->GetMethodID(fcls, "<init>", "(Ljava/lang/String;)V");
	jstring text = env->NewStringUTF(msg);
	if (add && ctor && text) {
		jobject cleanup = env->NewObject(fcls, ctor, text);
		if (cleanup) {
			env->CallVoidMethod(pending, add, cleanup);
			env->DeleteLocalRef(cleanup);
		}
	}
	if (text) env->DeleteLocalRef(text);
	env->DeleteLocalRef(fcls);
	env->DeleteLocalRef(tcls);
	if (env->ExceptionCheck()) env->ExceptionClear();
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_usb_fs_FatFsNative_nativeOpenBlock(JNIEnv *env, jclass, jobject callback,
					jint sectorSize, jlong sectorCount)
try
{
	if (!callback || sectorSize < 512 || sectorSize > 4096 || sectorCount <= 0) return 0;
	JavaVM *jvm = nullptr;
	if (env->GetJavaVM(&jvm) != 0 || !jvm) return 0;
	jclass cls = env->GetObjectClass(callback);
	if (!cls) return 0;
	jmethodID readMid = env->GetMethodID(cls, "readSectors", "(J[BI)I");
	jmethodID writeMid = env->GetMethodID(cls, "writeSectors", "(J[BI)I");
	jmethodID syncMid = env->GetMethodID(cls, "sync", "()I");
	env->DeleteLocalRef(cls);
	if (!readMid || !writeMid || !syncMid) return 0;

	jobject cbGlobal = env->NewGlobalRef(callback);
	if (!cbGlobal) return 0;

	auto *ctx = new JniBlockCtx();
	ctx->jvm = jvm;
	ctx->callback = cbGlobal;
	ctx->readMid = readMid;
	ctx->writeMid = writeMid;
	ctx->syncMid = syncMid;
	ctx->sector_size = static_cast<uint32_t>(sectorSize);
	ctx->sector_count = static_cast<uint64_t>(sectorCount);
	ctx->ops.read = jni_read;
	ctx->ops.write = jni_write;
	ctx->ops.sync = jni_sync;
	ctx->ops.ctx = ctx;
	ctx->ops.sector_size = ctx->sector_size;
	ctx->ops.sector_count = ctx->sector_count;

	uint64_t handle = usb_block_register(&ctx->ops);
	if (handle == 0) {
		env->DeleteGlobalRef(ctx->callback);
		if (ctx->scratch) env->DeleteGlobalRef(ctx->scratch);
		delete ctx;
		return 0;
	}
	return static_cast<jlong>(handle);
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeCloseBlock(JNIEnv *env, jclass, jlong handle)
try
{
	if (handle <= 0) return;
	uint64_t bhandle = static_cast<uint64_t>(handle);
	UsbBlockOps ops;
	if (usb_block_take(bhandle, &ops) != 0) return;
	auto *ctx = static_cast<JniBlockCtx *>(ops.ctx);
	if (ctx) {
		if (ctx->scratch) {
			env->DeleteGlobalRef(ctx->scratch);
			ctx->scratch = nullptr;
		}
		if (ctx->callback) {
			env->DeleteGlobalRef(ctx->callback);
			ctx->callback = nullptr;
		}
		delete ctx;
	}
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT jlong JNICALL
Java_usb_fs_FatFsNative_nativeMount(JNIEnv *env, jclass, jlong blockHandle, jint sectorSize,
				    jlong sectorCount, jintArray outKind)
try
{
	FatFsKind kind = FAT_KIND_UNKNOWN;
	uint64_t vol = 0;
	int rc = fat_engine_mount(static_cast<uint64_t>(blockHandle),
				  static_cast<uint32_t>(sectorSize),
				  static_cast<uint64_t>(sectorCount), &kind, &vol);
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException", ("mount failed: " + std::to_string(rc)).c_str());
		return 0;
	}
	if (outKind) {
		jint k = static_cast<jint>(kind);
		env->SetIntArrayRegion(outKind, 0, 1, &k);
	}
	return static_cast<jlong>(vol);
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_fs_FatFsNative_nativeUmount(JNIEnv *env, jclass, jlong volume)
try
{
	int rc = fat_engine_umount(static_cast<uint64_t>(volume));
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException",
			  ("umount failed: " + std::to_string(rc)).c_str());
	}
	return static_cast<jint>(rc);
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return -1;
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeSync(JNIEnv *env, jclass, jlong volume)
try
{
	int rc = fat_engine_sync(static_cast<uint64_t>(volume));
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException",
			  ("sync failed: " + std::to_string(rc)).c_str());
	}
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_usb_fs_FatFsNative_nativeList(JNIEnv *env, jclass, jlong volume, jstring path)
try
{
	std::string p;
	if (!jstring_or_throw(env, path, p)) return nullptr;
	/* Single directory traversal when it fits the first buffer; only a
	 * directory that outgrows it pays a second pass sized to the exact
	 * total reported by the first (fat_engine_list always reports it). */
	size_t cap = 256;
	std::vector<FatDirEnt> tmp;
	size_t count = 0;
	int rc = 0;
	bool retried_for_growth = false;
	for (;;) {
		tmp.assign(cap, FatDirEnt{});
		count = 0;
		rc = fat_engine_list(static_cast<uint64_t>(volume), p.c_str(),
				     tmp.data(), tmp.size(), &count);
		if (rc != 0) {
			throw_fat(env, "usb/fs/FatFsException", ("list failed: " + std::to_string(rc)).c_str());
			return nullptr;
		}
		if (count <= tmp.size()) break;
		/* The directory may keep growing between passes; retry once with
		 * the exact size, then clamp to what the last pass actually
		 * filled instead of livelocking on a moving target. */
		if (retried_for_growth) {
			count = tmp.size();
			break;
		}
		retried_for_growth = true;
		cap = count;
	}
	jclass entryCls = env->FindClass("usb/fs/FatDirEntry");
	if (!entryCls) return nullptr;
	jmethodID ctor = env->GetMethodID(entryCls, "<init>", "(Ljava/lang/String;ZJB)V");
	if (!ctor) {
		env->DeleteLocalRef(entryCls);
		return nullptr;
	}
	jobjectArray arr = env->NewObjectArray(static_cast<jsize>(count), entryCls, nullptr);
	if (!arr) {
		env->DeleteLocalRef(entryCls);
		return nullptr;
	}
	for (size_t i = 0; i < count && i < tmp.size(); i++) {
		jstring name = to_jstring(env, tmp[i].name);
		if (!name || env->ExceptionCheck()) {
			if (name) env->DeleteLocalRef(name);
			env->DeleteLocalRef(arr);
			env->DeleteLocalRef(entryCls);
			return nullptr;
		}
		jobject obj = env->NewObject(entryCls, ctor, name, tmp[i].is_dir ? JNI_TRUE : JNI_FALSE,
					     static_cast<jlong>(tmp[i].size),
					     static_cast<jbyte>(tmp[i].attrib));
		env->DeleteLocalRef(name);
		if (!obj || env->ExceptionCheck()) {
			if (obj) env->DeleteLocalRef(obj);
			env->DeleteLocalRef(arr);
			env->DeleteLocalRef(entryCls);
			return nullptr;
		}
		env->SetObjectArrayElement(arr, static_cast<jsize>(i), obj);
		env->DeleteLocalRef(obj);
		if (env->ExceptionCheck()) {
			env->DeleteLocalRef(arr);
			env->DeleteLocalRef(entryCls);
			return nullptr;
		}
	}
	env->DeleteLocalRef(entryCls);
	return arr;
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return nullptr;
}


extern "C" JNIEXPORT jobject JNICALL
Java_usb_fs_FatFsNative_nativeStat(JNIEnv *env, jclass, jlong volume, jstring path)
try
{
	std::string p;
	if (!jstring_or_throw(env, path, p)) return nullptr;
	FatStat st{};
	int rc = fat_engine_stat(static_cast<uint64_t>(volume), p.c_str(), &st);
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException", ("stat failed: " + std::to_string(rc)).c_str());
		return nullptr;
	}
	jclass entryCls = env->FindClass("usb/fs/FatDirEntry");
	if (!entryCls) return nullptr;
	jmethodID ctor = env->GetMethodID(entryCls, "<init>", "(Ljava/lang/String;ZJB)V");
	if (!ctor) {
		env->DeleteLocalRef(entryCls);
		return nullptr;
	}
	jstring name = to_jstring(env, st.name);
	if (!name || env->ExceptionCheck()) {
		if (name) env->DeleteLocalRef(name);
		env->DeleteLocalRef(entryCls);
		return nullptr;
	}
	jobject obj = env->NewObject(entryCls, ctor, name, st.is_dir ? JNI_TRUE : JNI_FALSE,
			      static_cast<jlong>(st.size), static_cast<jbyte>(st.attrib));
	env->DeleteLocalRef(name);
	env->DeleteLocalRef(entryCls);
	if (!obj || env->ExceptionCheck()) {
		if (obj) env->DeleteLocalRef(obj);
		return nullptr;
	}
	return obj;
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeMkdir(JNIEnv *env, jclass, jlong volume, jstring path)
try
{
	std::string p;
	if (!jstring_or_throw(env, path, p)) return;
	int rc = fat_engine_mkdir(static_cast<uint64_t>(volume), p.c_str());
	if (rc != 0) throw_fat(env, "usb/fs/FatFsException", ("mkdir failed: " + std::to_string(rc)).c_str());
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeDelete(JNIEnv *env, jclass, jlong volume, jstring path)
try
{
	std::string p;
	if (!jstring_or_throw(env, path, p)) return;
	int rc = fat_engine_delete(static_cast<uint64_t>(volume), p.c_str());
	if (rc != 0) throw_fat(env, "usb/fs/FatFsException", ("delete failed: " + std::to_string(rc)).c_str());
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeRename(JNIEnv *env, jclass, jlong volume, jstring from, jstring to)
try
{
	std::string a, b;
	if (!jstring_or_throw(env, from, a) || !jstring_or_throw(env, to, b)) return;
	int rc = fat_engine_rename(static_cast<uint64_t>(volume), a.c_str(), b.c_str());
	if (rc != 0) throw_fat(env, "usb/fs/FatFsException", ("rename failed: " + std::to_string(rc)).c_str());
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_usb_fs_FatFsNative_nativeRead(JNIEnv *env, jclass, jlong volume, jstring path, jlong offset,
				   jint length)
try
{
	std::string p;
	if (!jstring_or_throw(env, path, p)) return nullptr;
	if (length < 0 || length > kMaxFatReadLength) {
		throw_fat(env, "usb/fs/FatFsException",
			  length < 0 ? "negative length" : "length exceeds maximum read size");
		return nullptr;
	}
	std::vector<uint8_t> buf(static_cast<size_t>(length));
	size_t got = 0;
	int rc = fat_engine_read_file(static_cast<uint64_t>(volume), p.c_str(),
				      static_cast<uint64_t>(offset), buf.data(), buf.size(), &got);
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException", ("read failed: " + std::to_string(rc)).c_str());
		return nullptr;
	}
	jbyteArray out = env->NewByteArray(static_cast<jsize>(got));
	if (!out) return nullptr;
	if (got > 0) {
		env->SetByteArrayRegion(out, 0, static_cast<jsize>(got),
					reinterpret_cast<const jbyte *>(buf.data()));
		if (env->ExceptionCheck()) {
			env->DeleteLocalRef(out);
			return nullptr;
		}
	}
	return out;
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return nullptr;
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_fs_FatFsNative_nativeWrite(JNIEnv *env, jclass, jlong volume, jstring path, jlong offset,
					    jbyteArray data, jlong plannedTotalSize, jboolean create,
					    jboolean exclusiveCreate)
try
{
	std::string p;
	if (!jstring_or_throw(env, path, p)) return -1;
	if (!data) {
		throw_fat(env, "usb/fs/FatFsException", "null data");
		return -1;
	}
	jsize len = env->GetArrayLength(data);
	std::vector<uint8_t> buf(static_cast<size_t>(len));
	if (len > 0) {
		env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte *>(buf.data()));
		if (env->ExceptionCheck()) return -1;
	}
	size_t wrote = 0;
	int createMode = create ? (exclusiveCreate ? 2 : 1) : 0;
	int rc = fat_engine_write_file(static_cast<uint64_t>(volume), p.c_str(),
				       static_cast<uint64_t>(offset), buf.data(), buf.size(), &wrote,
				       static_cast<uint64_t>(plannedTotalSize), createMode);
    if (rc == FAT_ENGINE_CLEANUP_FAILED) {
        throw_fat(env, "usb/fs/FatFsException",
                  ("exclusive create cleanup failed; temporary file may remain: " + p).c_str());
        return -1;
    }
    if (rc == 8 && exclusiveCreate) {
        throw_fat(env, "usb/fs/FileExistsException",
                  ("exclusive create failed, already exists: " + p).c_str());
        return -1;
    }
	if (rc == FAT_ENGINE_FILE_TOO_LARGE) {
		throw_fat(env, "usb/fs/FileTooLargeException",
			  "file exceeds filesystem size limit");
		return -1;
	}
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException", ("write failed: " + std::to_string(rc)).c_str());
		return -1;
	}
	return static_cast<jint>(wrote);
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return -1;
}


extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeAllocateFilledFile(JNIEnv *env, jclass, jlong volume,
						  jstring path, jlong size, jbyte fill,
						  jobject callbacks)
try
{
	if (!callbacks) {
		throw_fat(env, "usb/fs/FatFsException", "allocate callbacks missing");
		return;
	}
	jclass cls = env->GetObjectClass(callbacks);
	if (!cls) return;
	jmethodID cancelled_mid = env->GetMethodID(cls, "cancelled", "()Z");
	jmethodID progress_mid = cancelled_mid
		? env->GetMethodID(cls, "progress", "(JJ)V")
		: nullptr;
	env->DeleteLocalRef(cls);
	if (!cancelled_mid || !progress_mid) return;

	FatAllocJniCtx ctx;
	ctx.env = env;
	ctx.callbacks = callbacks;
	ctx.cancelled_mid = cancelled_mid;
	ctx.progress_mid = progress_mid;

	std::string p;
	if (!jstring_or_throw(env, path, p)) return;
	int rc = fat_engine_allocate_filled_file(static_cast<uint64_t>(volume), p.c_str(),
						 static_cast<uint64_t>(size),
						 static_cast<unsigned char>(fill),
						 alloc_cancelled, alloc_progress, &ctx);
	if (ctx.pending) {
		if (env->ExceptionCheck()) env->ExceptionClear();
		if (rc == FAT_ENGINE_CLEANUP_FAILED) {
			note_cleanup_suppressed(env, ctx.pending,
				"allocation cleanup failed; partial file may remain");
		}
		env->Throw(ctx.pending);
		return;
	}
	if (env->ExceptionCheck()) return;
	if (ctx.failed) {
		throw_fat(env, "usb/fs/FatFsException", "allocate callback failed");
		return;
	}
	if (rc == FAT_ENGINE_CANCELLED) {
		throw_fat(env, "java/util/concurrent/CancellationException",
			  "file allocation cancelled");
		return;
	}
	if (rc == (int)FR_EXIST) {
		throw_fat(env, "usb/fs/FileExistsException",
			  ("file already exists: " + p).c_str());
		return;
	}
	if (rc == FAT_ENGINE_FILE_TOO_LARGE) {
		throw_fat(env, "usb/fs/FileTooLargeException",
			  "file exceeds filesystem size limit");
		return;
	}
	if (rc == FAT_ENGINE_CLEANUP_FAILED) {
		throw_fat(env, "usb/fs/FatFsException",
			  ("allocate cleanup failed; partial file may remain: " + p).c_str());
		return;
	}
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException",
			  ("allocate failed: " + std::to_string(rc)).c_str());
	}
}
catch (...) {
	throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeFormatFileAsExt4(JNIEnv *env, jclass, jlong volume,
						jstring path, jstring label,
						jstring persistenceConfContent)
try
{
	std::string p, l, pc;
	if (!jstring_or_throw(env, path, p) || !jstring_or_throw(env, label, l)) return;
	const char *pc_ptr = nullptr;
	if (persistenceConfContent) {
		if (!jstring_or_throw(env, persistenceConfContent, pc)) return;
		pc_ptr = pc.c_str();
	}
	int rc = fat_engine_format_file_as_ext4(static_cast<uint64_t>(volume), p.c_str(),
						l.c_str(), pc_ptr);
	if (rc == FAT_ENGINE_FILE_TOO_LARGE) {
		throw_fat(env, "usb/fs/FileTooLargeException",
			  "file exceeds filesystem size limit");
		return;
	}
	if (rc == -ENOTSUP) {
		throw_fat(env, "usb/fs/FatFsException", "ext engine not built");
		return;
	}
	if (rc == -ENAMETOOLONG) {
		throw_fat(env, "java/lang/IllegalArgumentException",
			  "ext4 label exceeds 15 bytes");
		return;
	}
	if (rc == FAT_ENGINE_CLEANUP_FAILED) {
		throw_fat(env, "usb/fs/FatFsException",
			  ("ext4 image cleanup failed; partial file may remain: " + p).c_str());
		return;
	}
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException",
			  ("ext4 image format failed: " + std::to_string(rc)).c_str());
	}
}
catch (...) {
	throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeMkfs(JNIEnv *env, jclass, jlong blockHandle, jint sectorSize,
				   jlong sectorCount, jint type, jint auSizeBytes)
try
{
	int rc = fat_engine_mkfs(static_cast<uint64_t>(blockHandle),
				 static_cast<uint32_t>(sectorSize),
				 static_cast<uint64_t>(sectorCount),
				 static_cast<FatMkfsType>(type),
				 static_cast<uint32_t>(auSizeBytes > 0 ? auSizeBytes : 0));
	if (rc != 0) throw_fat(env, "usb/fs/FatFsException", ("mkfs failed: " + std::to_string(rc)).c_str());
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT jstring JNICALL
Java_usb_fs_FatFsNative_nativeGetLabel(JNIEnv *env, jclass, jlong blockHandle, jint sectorSize,
				       jlong sectorCount)
try
{
	char label[128];
	int rc = fat_engine_get_label(static_cast<uint64_t>(blockHandle),
				      static_cast<uint32_t>(sectorSize),
				      static_cast<uint64_t>(sectorCount), label, sizeof(label));
	if (rc != 0) throw_fat(env, "usb/fs/FatFsException", ("get label failed: " + std::to_string(rc)).c_str());
	return to_jstring(env, label);
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_usb_fs_FatFsNative_nativeSetLabel(JNIEnv *env, jclass, jlong blockHandle, jint sectorSize,
				       jlong sectorCount, jstring label)
try
{
	std::string text;
	if (!jstring_or_throw(env, label, text)) return;
	int rc = fat_engine_set_label(static_cast<uint64_t>(blockHandle),
				      static_cast<uint32_t>(sectorSize),
				      static_cast<uint64_t>(sectorCount), text.c_str());
	if (rc != 0) throw_fat(env, "usb/fs/FatFsException", ("set label failed: " + std::to_string(rc)).c_str());
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
}

extern "C" JNIEXPORT jint JNICALL
Java_usb_fs_FatFsNative_nativeProbe(JNIEnv *, jclass, jlong blockHandle, jint sectorSize,
				    jlong sectorCount)
{
	return static_cast<jint>(fat_engine_probe(static_cast<uint64_t>(blockHandle),
						  static_cast<uint32_t>(sectorSize),
						  static_cast<uint64_t>(sectorCount)));
}

extern "C" JNIEXPORT jlong JNICALL
Java_usb_fs_FatFsNative_nativeMaxFileSize(JNIEnv *, jclass, jint kind)
{
	return static_cast<jlong>(fat_engine_max_file_size(static_cast<FatFsKind>(kind)));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_usb_fs_FatFsNative_nativeUsage(JNIEnv *env, jclass, jlong volume, jlongArray out)
try
{
	if (!out || env->GetArrayLength(out) < 2) {
		throw_fat(env, "usb/fs/FatFsException", "usage: output array too small");
		return JNI_FALSE;
	}
	uint64_t total = 0;
	uint64_t free_bytes = 0;
	int rc = fat_engine_usage(static_cast<uint64_t>(volume), &total, &free_bytes);
	if (rc != 0) {
		throw_fat(env, "usb/fs/FatFsException",
			  ("space query failed: " + std::to_string(rc)).c_str());
		return JNI_FALSE;
	}
	jlong values[2] = { static_cast<jlong>(total), static_cast<jlong>(free_bytes) };
	env->SetLongArrayRegion(out, 0, 2, values);
	return JNI_TRUE;
}
catch (...) {
    throw_fat(env, "usb/fs/FatFsException", "native operation failed: out of memory");
    return JNI_FALSE;
}
