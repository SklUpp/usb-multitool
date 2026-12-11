# ADR-003: One transfer model for USB ↔ SAF, including folder import

Status: accepted; P3 implemented in `c32a8e0..8479306` with the deviations noted under
"Implementation status" below.
Date: 2026-12-11

## Context

The transfer layer already has the pieces but not one model:

- `UploadService.uploadTree` walks SAF→USB recursively (depth 64, path-local cycle set,
  per-file conflict callback, chunk cancellation) but has **no cursor**: a parked conflict
  cannot resume without re-walking, and re-walking already-copied files raises false conflicts.
- `DownloadService.downloadTree` / `BatchTransferService.downloadChildren` have a cursor
  (`DownloadCursor(remainingRoots, activeRoot, remainingRelative)`) and snapshot child names
  at every level, which is the pattern that makes resume correct.
- Upload park (`ParkedFilesBatch.UploadDocs`) is a flat URI list; there is no directory or
  ancestor state. Resume only avoids re-copying because settled URIs were removed.
- `SafBackupFolder` accepts any tree URI but hides `rootDocumentUri` and has no recursive
  listing; `BatchSafFolder` mixes read and write, so a read-only source cannot be expressed.
- New uploads write final names directly; replacements use temp `t`/`b` siblings and rename.
  Downloads write directly into the final SAF document (no provider rename).
- Transfer picks use transient grants; park state is in memory only.

## Decision

1. **`UploadCursor` mirrors `DownloadCursor`**: sibling root names, active root name,
   remaining relative names, plus the ancestor source-URI chain for cycle-safe resume.
   Cursor transitions live in a pure function object and are host-tested without Android.
2. **One park shape**: `TransferPark(source, sink, cursor, conflict)`; `ParkedFilesBatch`
   variants become adapters over it. Conflict identity is `(root, relativePath)`, not a single
   `pathLabel` string.
3. **Resume-aware directories**: upload gets a `resumeInsideRoot` equivalent; re-entering a
   directory that this batch already created reuses it without asking.
4. **Atomic new uploads**: write `name.part`, `volume.rename` on success; resume deletes stale
   `.part` siblings owned by the batch. Downloads stay direct (SAF has no rename).
5. **Read-only source port**: split `BatchSafFolder` into `SafSourceTree` (`listChildren`,
   root document) and `SafSinkTree` (create/delete); `SafBackupFolder` implements both.
   Expose `rootDocumentUri`/root `SafDocument` for synthesizing `uploadTree(sources=...)`.
6. **Folder import UI**: `OpenDocumentTree` launcher, intent/effect, coordinator builds a
   `SafBackupFolder`, synthetic root `SafDocument`, and calls `uploadTree` with the chosen
   conflict policy. Persistable grant is optional; without it, park/resume dies with the
   process (documented, same as today).
7. **Compatibility**: keep existing `uploadTree`/`uploadDocuments` overloads; cursor is an
   optional parameter with defaults so current callers and tests keep compiling.

## Implementation status (2026-12-11)

- Decisions 1, 3, 6, 7 are implemented: `UploadCursor` (with `remainingChildren` sibling
  snapshot), directory reuse on resume, the folder-import launcher/effect/coordinator path,
  and optional cursor parameters on the existing overloads.
- Decision 2 is partial: park is still `ParkedFilesBatch.UploadFolder` and conflict identity
  is still `pathLabel`; `TransferPark` was not introduced.
- Decision 4 is implemented for new uploads: the resolver upload stages into the
  deterministic `.name.part` sibling (falling back to a collision-free `.up-p-` sibling
  when the derived name would exceed 255 UTF-16 units or 255 UTF-8 bytes), syncs, then
  `volume.rename`s it to the final name. Failure/cancel deletes the marker. A fresh upload
  fails closed if a legal user file named `.name.part` already exists; only a tree-resume
  cursor node for that exact target reclaims the marker. Flat parked-batch resumes always
  fail closed, because none of their remaining targets was mid-upload. Replacement uploads
  keep the `t`/`b` scheme and direct writes.
- Decision 5 is not implemented: `BatchSafFolder` still mixes read and write.
- Cycle-safe resume seeds the cycle set at the resume root instead of replaying
  `ancestorUris`; `ancestorUris` is published for future durable park only.

## Invariants

- Cursor is published **before** every conflict, like `downloadChildren`.
- Resume never re-queries a settled directory; child-name snapshots are authoritative.
- Directory conflicts: `ReplaceFile` remains invalid; `Skip` reuses an existing empty dir.
- Cancellation stays cooperative between files and between chunks.
- Progress stays per file/dir path; no aggregate bytes for trees (unknown before walk).

## Consequences

- Folder import preserves structure and survives conflict dialogs.
- `.part` leftovers are reclaimed only by a tree-resume cursor node for the exact pending
  target; fresh uploads and flat parked-batch resumes fail closed instead of deleting a
  legal user file with the same name. Free-space checks count the final size only once
  (part file is renamed, not copied).
- Park is still in-memory: process death loses cursor and transient grant. Durable resume is a
  separate pipeline (serialized park + persisted grant), not part of P3.
