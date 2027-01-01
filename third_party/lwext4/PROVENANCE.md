# lwext4 provenance

- Pin URL: https://github.com/gkostka/lwext4/archive/b2d8fe025940cf4091fc40334aedd64d56034cdc.tar.gz
- Commit: `b2d8fe025940cf4091fc40334aedd64d56034cdc` (master, 2026-11-21)
- Previous pin `58bcf89a121b72d4fb66334f1693d3b30e4cb9c5` (2022-09-22) and the `v1.0.0` tag fallback were removed: both predate the bitmap OOB, `lb_size == 0` SIGFPE, and `ext4_fwrite` underflow fixes. Fetch now fails closed on the pinned commit.
- Upstream fixes verified at this commit: `ext4_sb_check_geometry` (PR #111 `b9c842f168e6`), `ext4_fs_bitmap_mark_block` bounds + `bit_max > bitmap_bits` (`EIO`) + `ext4_fs_mark_bitmap_end` in `ext4_fs_init_block_bitmap`, `!lb_bsize` refusal in `ext4_block_set_lb_size`, `fpos > fsize` refusal in `ext4_fwrite` (#115 `add39bb4627d`). No additional local security patch was needed.
- Local patches still applied by `scripts/fetch-third-party.sh` (SHA-256 pinned there, unchanged): `lwext4-umount-teardown-on-fini-fail.patch`, `lwext4-o-excl-existing.patch`, `lwext4-dir-entry-size.patch`; all three `git apply --check` cleanly on this commit.
- License: GPL-2.0-or-later (see upstream `LICENSE`; some files carry their own notice)
- Fetched into this working tree with user approval for local EXT engine work
- Tracked `README.md` in git is the project placeholder (CI-fetch note), not the upstream README
- Upstream README from the tarball was not kept under the tracked path (whitespace fails `git diff --check`); copy outside tree if needed: `${TMPDIR}/lwext4-upstream-README.md`
- CI continues to use `scripts/fetch-third-party.sh` when `include/ext4.h` is missing
