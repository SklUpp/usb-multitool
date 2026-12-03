#ifndef FAT_ENGINE_H
#define FAT_ENGINE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum FatFsKind {
	FAT_KIND_UNKNOWN = 0,
	FAT_KIND_FAT12 = 12,
	FAT_KIND_FAT16 = 16,
	FAT_KIND_FAT32 = 32,
	FAT_KIND_EXFAT = 64
} FatFsKind;

typedef enum FatMkfsType {
	FAT_MKFS_FAT = 1,
	FAT_MKFS_FAT32 = 2,
	FAT_MKFS_EXFAT = 4,
	FAT_MKFS_ANY = 7
} FatMkfsType;

/* FatFs FF_LFN_BUF (768) plus the terminating NUL. */
#define FAT_ENGINE_NAME_MAX 769

typedef struct FatDirEnt {
	char name[FAT_ENGINE_NAME_MAX];
	uint8_t is_dir;
	uint64_t size;
	uint8_t attrib;
} FatDirEnt;

typedef struct FatStat {
	char name[FAT_ENGINE_NAME_MAX];
	uint8_t is_dir;
	uint64_t size;
	uint8_t attrib;
} FatStat;

/* Engine-local status outside FatFs FRESULT range. */
#define FAT_ENGINE_FILE_TOO_LARGE 100
#define FAT_ENGINE_CLEANUP_FAILED 101
#define FAT_ENGINE_CANCELLED 102
#define FAT_ENGINE_BUSY 103

/* Max file size accepted before create. FAT12/16/32: 4GiB-1; exFAT: effectively unlimited here. */
uint64_t fat_engine_max_file_size(FatFsKind kind);

int fat_engine_mount(uint64_t block_handle, uint32_t sector_size, uint64_t sector_count,
		     FatFsKind *out_kind, uint64_t *out_volume);
/*
 * Unregisters the volume and unbinds its drive. Flushes first only when this
 * mount may hold state that never reached the medium: a dirty FatFs window,
 * FSInfo/PercInUse flagged after a write-path attempt, or an unconfirmed
 * CTRL_SYNC from an earlier failed flush. A clean or read-only volume closes
 * with no I/O at all, which matters after detach when writes and CTRL_SYNC are
 * already failing. The handle is invalid afterwards (a second call returns
 * FR_INVALID_OBJECT, never touching a freed or rebound drive). Returns the
 * first flush/unmount error or FR_OK; later errors are dropped because the
 * teardown cannot be retried.
 */
int fat_engine_umount(uint64_t volume);
/*
 * Flushes pending FatFs state (cached window plus FAT32 FSInfo / exFAT
 * PercInUse) and the transport. Returns FR_OK without any I/O when nothing is
 * pending — in particular a read-only browse that only set the advisory FSInfo
 * flag never writes metadata. A CTRL_SYNC failure is remembered even though
 * sync_fs already cleared wflag/fsi_flag and f_sync clears FA_MODIFIED, so a
 * later call retries the barrier; FR_OK means the barrier was confirmed.
 */
int fat_engine_sync(uint64_t volume);

/*
 * Metadata-only space query: total and free bytes inside the mounted
 * filesystem (FAT cluster count x cluster size, exFAT allocation bitmap).
 * Read-only; never mounts/unmounts and never writes the media.
 * Returns FR_OK and writes both outputs, or a FatFs FRESULT on failure.
 */
int fat_engine_usage(uint64_t volume, uint64_t *out_total_bytes,
		     uint64_t *out_free_bytes);

int fat_engine_list(uint64_t volume, const char *path, FatDirEnt *out, size_t cap, size_t *out_count);
int fat_engine_stat(uint64_t volume, const char *path, FatStat *out);
int fat_engine_mkdir(uint64_t volume, const char *path);
int fat_engine_delete(uint64_t volume, const char *path);
int fat_engine_rename(uint64_t volume, const char *from, const char *to);

int fat_engine_read_file(uint64_t volume, const char *path, uint64_t offset,
			 void *buf, size_t len, size_t *out_read);
/* Rejects size > filesystem limit before creating destination. Sequential
 * offset calls keep one FIL open; fat_engine_sync/umount/delete/rename flush it. */
int fat_engine_write_file(uint64_t volume, const char *path, uint64_t offset,
                          const void *buf, size_t len, size_t *out_written,
                          uint64_t planned_total_size, int create_mode);

/* Creates a new file of exactly size bytes filled with fill. Fails with
 * FR_EXIST when the path already exists; never truncates another file.
 * Writes every chunk densely, syncs periodically, and polls cancelled before
 * the first chunk and after each chunk. Cancellation removes the partial file. */
typedef int (*FatAllocCancelledFn)(void *ctx);
typedef void (*FatAllocProgressFn)(void *ctx, uint64_t done, uint64_t total);
int fat_engine_allocate_filled_file(uint64_t volume, const char *path,
				    uint64_t size, unsigned char fill,
				    FatAllocCancelledFn cancelled,
				    FatAllocProgressFn progress, void *ctx);

/*
 * Opens an existing FAT/exFAT file image, adapts it to a seekable usb_block
 * backend, and formats it as ext4 through lwext4. No discard is issued.
 * When persistence_conf is non-NULL, mounts the new filesystem read-write,
 * writes it to /persistence.conf, syncs, and unmounts before returning.
 * Returns -ENOTSUP when the build has no ext engine.
 */
int fat_engine_format_file_as_ext4(uint64_t volume, const char *path,
				   const char *label,
				   const char *persistence_conf);

int fat_engine_mkfs(uint64_t block_handle, uint32_t sector_size, uint64_t sector_count,
		    FatMkfsType type, uint32_t au_size_bytes);

/* Writes the label of an already formatted FAT/exFAT volume via f_setlabel. */
int fat_engine_set_label(uint64_t block_handle, uint32_t sector_size, uint64_t sector_count,
			 const char *label);

/* Reads the label of a formatted FAT/exFAT volume via f_getlabel (UTF-8, NUL-terminated). */
int fat_engine_get_label(uint64_t block_handle, uint32_t sector_size, uint64_t sector_count,
			 char *out, size_t cap);

FatFsKind fat_engine_probe(uint64_t block_handle, uint32_t sector_size, uint64_t sector_count);

#ifdef __cplusplus
}
#endif

#endif /* FAT_ENGINE_H */
