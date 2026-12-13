# Guest Surface Runtime POC

Status: isolated implementation branch; the WWM-backed Stage-2 path remains disabled after repeat SurfaceFlinger crashes. The synthetic View probe now uses the public SurfaceControlViewHost.setView(View, int, int) API directly with the host-token constructor. Rebuild and controlled device validation are pending. Guest Activity embedding is still NOT implemented.

Base revision: `89b59836c66f173756a4ae258cf379a957649820`

Branch: `experiment/guest-surface-runtime-poc`

## Objective

Replace the current proxy-to-normal-Activity handoff with a guest Activity window that is rendered into a host-owned surface in the Mereview car UI. The POC must not use a VirtualDisplay, `ActivityOptions.setLaunchDisplayId()`, root, or Shizuku.

## Confirmed baseline behavior

At the pinned revision:

1. `ActivityStack.startActivityInNewTaskLocked()` creates a guest process and proxy intent, then calls `BlackBoxCore.getContext().startActivity(shadow)`.
2. `ProxyActivity.onCreate()` calls `finish()`, then `startActivity(record.mTarget)`.
3. `ProxyActivityRecord` contains only `userId`, `ActivityInfo`, target `Intent`, and an activity-record Binder token. It has no host surface, window session, or embedding handle.
4. `HCallbackProxy` rewrites the framework launch record's Intent and ActivityInfo to the guest target after Android has already accepted a real Activity launch.
5. `AppInstrumentation` hooks Instrumentation and delegates Activity creation/callbacks. It does not provide a guest WindowManager or attach the Activity decor to a host surface.

This is a process/package virtualization layer with Android's normal Activity/window launch path, not an embedded Activity runtime.

## Stage 0 — SurfaceView embedding plumbing

An isolated helper was added at
`Bcore/src/main/java/top/niunaijun/blackbox/surface/SurfaceViewEmbedder.java`, with a manual host test at
`app/src/main/java/top/niunaijun/blackboxa/view/surface/SurfaceEmbeddingProbeActivity.kt`.

It attempts to:
1. Require an attached, measured host `SurfaceView` with a valid display and host token.
2. Create a real `SurfaceControlViewHost` on that display.
3. Invoke the platform `setView(View, int, int)` entry point and obtain a `SurfacePackage`.
4. Attach that package to the host `SurfaceView`, with an explicit close path.

Important limits:
- This helper embeds an ordinary supplied `View`; it does **not** embed a Guest Activity.
- `setView(View, int, int)` is a public API from API 30 and this branch now calls it directly. The previous reflection-based access was unnecessary and has been removed. This removes one hidden-API uncertainty but does not solve Guest Activity window ownership.
- A dedicated manual probe Activity is registered under action
  `top.niunaijun.blackbox.action.SURFACE_EMBED_PROBE`; it hosts a SurfaceView and
  attempts to embed a TextView/Button hierarchy. This Activity itself is a normal
  top-level host window, so it does not satisfy the Guest Activity containment gate.
- This change has not been compiled or run on a device. It is a probe, not a passing result.

Stage 0 passes only after a build and a device test show a real View rendered inside the host SurfaceView, with no separate top-level window. Even then, Gate A still requires replacing the supplied View with the actual Guest Activity decor and proving Activity window/lifecycle ownership.

## Stage 1 — Guest window API inventory

Added `GuestWindowApiProbeActivity` at
`app/src/main/java/top/niunaijun/blackboxa/view/surface/GuestWindowApiProbeActivity.kt`
and registered action
`top.niunaijun.blackbox.action.GUEST_WINDOW_API_PROBE`.

This diagnostic reports the device's declarations for:
- `WindowlessWindowManager` constructors and relevant methods
- `SurfaceControlViewHost` constructors and relevant methods
- `Window` window/attachment methods
- the platform `Activity.attach(...)` signature

It is deliberately read-only. It does not instantiate an Activity, call hidden APIs,
or claim that a guest window has been embedded. Its output is needed before writing
an Android-version-specific attachment adapter; guessing the private
`Activity.attach` signature would make the next prototype unsafe and brittle.

Manual launch on a test device:
`adb shell am start -n <host.package>/top.niunaijun.blackboxa.view.surface.GuestWindowApiProbeActivity`

The next implementation gate is to use the captured API inventory to design a
windowless guest Activity attach path, then prove the real guest Activity decor
renders inside the host SurfaceView. A normal Activity launch or a synthetic View
does not pass that gate.

## Stage 2 — Safe host-token SurfaceControlViewHost probe

The initial WWM-backed implementation of this probe has been retired after three
SurfaceFlinger stack-overflow crashes on the Samsung SM-A528B. See
`Stage-2 incident review` below.

The current `WindowlessHostProbeActivity` deliberately uses
`SurfaceControlViewHost(Context, Display, hostToken)`. It does not construct a
`WindowlessWindowManager`, access `SurfaceView.surfaceControl`, or provide an
explicit SurfaceControl parent. The host-token constructor lets Android manage
the window/surface parent relationship.

The probe then reflectively invokes `setView(View, int, int)`, obtains the
`SurfacePackage`, and attaches it to the host SurfaceView. It remains a
synthetic View test, not a Guest Activity test. Even this safer path is pending
a fresh build and one controlled device test; stop immediately if any system
process crashes.

Manual launch (only from a newly built APK containing the safe host-token code):
`adb shell am start -n <host.package>/top.niunaijun.blackboxa.view.surface.WindowlessHostProbeActivity`

## POC architecture to prove

The work is split into explicit proof gates. Do not connect this runtime to Mereview's production Clone/MereviewSpace routes until every gate passes.

### Gate A — Guest window ownership

- Identify the exact Android 14 ActivityThread launch and Window attachment path used by the pinned library.
- Prevent the guest Activity from becoming a phone-visible top-level Activity.
- Create a windowless guest window session backed by a host-created `SurfaceControlViewHost` / `SurfacePackage`.
- Attach the guest Activity's actual decor hierarchy to that session. A synthetic Compose screen or copied screenshot is not acceptable.
- Demonstrate one minimal guest Activity appears inside the Mereview-owned host surface and nowhere else.

### Gate B — Input and lifecycle

- Route touch and pointer input to the guest hierarchy.
- Verify keyboard/IME composition, key events, Back, focus, and accessibility behavior.
- Verify configuration changes, surface resize, pause/resume, destroy, process death, and cleanup.
- Verify child dialogs, popups, and secondary windows are contained or explicitly rejected.

### Gate C — Compatibility

Test in this order:
1. Minimal Activity with TextView and Button.
2. A simple multi-Activity app.
3. WebView app.
4. Maps and Google Play Services as a separate compatibility gate.

## Technical investigation targets

- `Bcore/src/main/java/top/niunaijun/blackbox/core/system/am/ActivityStack.java`
- `Bcore/src/main/java/top/niunaijun/blackbox/proxy/ProxyActivity.java`
- `Bcore/src/main/java/top/niunaijun/blackbox/proxy/record/ProxyActivityRecord.java`
- `Bcore/src/main/java/top/niunaijun/blackbox/fake/service/HCallbackProxy.java`
- `Bcore/src/main/java/top/niunaijun/blackbox/fake/delegate/AppInstrumentation.java`
- Android 14 hidden Activity attach / Window / WindowManagerGlobal / WindowlessWindowManager APIs.

## Non-goals and safety rules

- Do not disguise the existing normal Activity or VirtualDisplay path as embedding.
- Do not add a fake `GuestSurfaceRuntime` interface without a functioning implementation.
- Do not transplant UI code that imports APIs absent from this pinned source.
- Keep the existing MereviewSpace branch and its BlackBox submodule untouched.
- Every experimental change stays on this branch until it builds and passes the containment gate.

## Current status

- Isolated branch created from the exact pinned NewBlackbox revision.
- Source audit confirms no existing `GuestSurfaceRuntime`, `IGuestSurfaceCallback`, or `SurfaceControlViewHost` implementation in this revision.
- Stage-2 Windowless Host probe source and manifest registration are committed; no build or device test result exists yet.
- Next task: build this branch, run WindowlessHostProbeActivity on the SM-A528B, and use its first failing step or touch-test result to decide whether the WWM-backed SurfaceControlViewHost path is viable.


## Stage-2 incident review — WWM-backed path disabled

Device evidence supplied for the Samsung SM-A528B (Android 14 / API 34):

- `/proc/uptime` increased from 9687.60 to 9739.12 seconds across the two checks. This rules out a kernel reboot during that observation interval; the user's brief Samsung logo / lock-screen transition is consistent with a system-process restart, not proof of a full kernel reboot.
- Bugreport tombstones show three SurfaceFlinger crashes at the times associated with the three probe launches. Each SurfaceFlinger tombstone reports SIGSEGV and stack overflow in repeated recursive frames of `android::Layer::setGameModeForTree(android::gui::GameMode)`.
- GNSS HIDL service tombstones report `DEAD_OBJECT` shortly after the SurfaceFlinger crashes. These appear to be secondary fallout; this is not established as the initiating fault.
- A later zygote64 tombstone reports a null-pointer dereference. Its relationship to the SurfaceFlinger failures is not established.

The former Stage-2 implementation explicitly constructed
`WindowlessWindowManager(Configuration, hostSurface.surfaceControl, hostSurface.hostToken)`,
then created a `SurfaceControlViewHost` using that manager, and finally attached its
`SurfacePackage` back to the same `hostSurface` with
`setChildSurfacePackage()`. This parent/attachment combination is now treated as
unsafe on the tested Samsung firmware. The exact internal SurfaceFlinger defect
cannot be proven from the tombstone alone, but the repeated temporal correlation
and recursive Layer stack make this path unsuitable for further device testing.

### Safety change

`WindowlessHostProbeActivity` has been changed to use only
`SurfaceControlViewHost(Context, Display, hostToken)`. It no longer reads
`SurfaceView.surfaceControl`, constructs a `WindowlessWindowManager`, or
passes an explicit SurfaceControl parent. Android owns the host-token window
relationship. The probe still embeds only a synthetic View and does not prove
Guest Activity embedding.

Do not re-enable the WWM-backed constructor/parent path on the SM-A528B. Do not
run the previous APK containing that implementation. Rebuild from the updated
branch before any further test. If the safe host-token probe also causes a
system-process crash, stop device testing and inspect the new tombstone before
changing the implementation again.

The next gate is a build followed by one controlled launch of the updated
host-token probe. Require a visible synthetic View and a successful touch test;
a PASS log without visible rendering and input is insufficient. Guest Activity
attachment remains a separate, unproven gate.


## Follow-up implementation branch — public Surface API cleanup

Branch: `feature/mereview-guest-activity-window-runtime`

Base: `experiment/guest-surface-runtime-poc` at `7a15a9cfd4f636912ddd593065fb59d49e677043`

Changes:
- `SurfaceViewEmbedder` now calls `SurfaceControlViewHost.setView(View, int, int)` directly.
- `WindowlessHostProbeActivity` now calls the same public API directly.
- Removed reflection and `InvocationTargetException` handling from these two paths.
- No WWM-backed parent path was reintroduced.
- No Guest Activity/Window embedding is claimed by this change.

Reason:
The Android SDK reference documents the three-argument `setView` method as public from API 30. This repository compiles against SDK 35, so reflective invocation was avoidable. The change narrows the probe's failure surface and makes the next device result more meaningful.

Next proof gates (still required):
1. Build the branch.
2. Run the safe synthetic View probe once on the SM-A528B and verify visible rendering plus touch interaction.
3. Inspect Android 14 Activity attach/window APIs from the device probe output.
4. Implement a real guest Activity window session only after the exact attach path is understood.
5. Demonstrate the actual guest Activity decor inside the Mereview-owned SurfaceView with no phone-visible top-level guest Activity.
6. Verify multiple Activities, dialogs, IME, Back, lifecycle, resize, and cleanup.

Do not merge this branch into Mereview production until the actual Guest Activity containment gate passes.
