# ADR-002: Disk work through a port instead of `DiskController.get()`

Status: implemented (P2)
Date: 2026-12-11

## Context

`DiskController` is a process-wide singleton: executor, USB claim, wake/service binding and
process-lifetime IO. Today `MainViewModel` calls `DiskController.get()` in 24 submit sites and
for claim/lifecycle/liveness, and two coordinators use it for submit/process-IO. This is a
service-locator dependency: the ViewModel cannot be constructed with a fake, and the
`MainViewModel` factory is constrained to `(Application, SavedStateHandle)`.

Research (P2) found the minimal capability set used by the UI side:

| Capability | Sites | Port method |
|---|---|---|
| submit operation | 24 VM + 1 destructive coordinator | `submit(op, token): OperationHandle` |
| attach lifecycle | `onConnected`, `onDisconnected` | same names |
| liveness predicate | `hasOutstandingWork()` | `hasOutstandingWork(): Boolean` |
| shared claim | `usbClaim` | `val usbClaim: UsbExclusiveClaim` |
| process IO | `runProcessIo` (VM + SAF picker) | **not on the port** — stays on the controller |

Wake/service binding (`bind`/`unbind`) is a `DiskService` concern and stays off the UI port.
Cancellation stays on `OperationHandle.cancel()`; no controller-level cancel.

## Decision

1. Add `DiskWorkAccess` in `usb/service`, next to `OperationSubmitter`; `DiskController`
   implements it. `OperationSubmitter` remains the narrow submit-only interface.
2. `MainViewModel` receives `DiskWorkAccess` through its constructor. Production wiring uses a
   `ViewModelProvider.Factory` in `MainActivity`; the factory is the only place allowed to call
   `DiskController.get()` (composition root).
3. `DestructiveOperationCoordinator` receives the same instance. `SafPickerCoordinator`
   keeps `DiskController.get()` for `runProcessIo`: process IO is intentionally not part of
   the UI port because it must survive ViewModel cancellation.
4. `DiskService` keeps binding to the concrete singleton: wake-lock ownership is not a
   ViewModel concern.
5. `ArchPortsTest` fences `DiskController.get()` by file **and count**: `MainActivity` (1,
   composition root), `MainViewModel` (2: test default + process-IO teardown),
   `SafPickerCoordinator` (1, process IO). Any extra resolution fails the build.

## Invariants the port must preserve

- One controller instance per process; the injected `usbClaim` is that instance's claim.
- `runProcessIo` stays on the controller scope (survives ViewModel cancellation).
- Initialization order: `MainViewModel.filesSession` may touch the controller before
  `DiskService.initialize`; binding must remain rebind-into-existing-executor.
- VM tests keep a defaulted factory path (`DiskController.get()`) so existing Robolectric tests
  compile without a custom factory; new tests inject a fake port.

## Consequences

- `MainViewModel` becomes constructible with a fake disk; the 24 submit sites are unchanged
  semantically.
- The factory becomes the single composition point; `setForTest` coupling in
  `OperationExecutorTest` must be revisited (tests that relied on the global now inject).
- No behavior change to claim fencing, generation checks or process-IO scope.
