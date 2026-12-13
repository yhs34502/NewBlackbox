# Guest Activity Window Ownership — Design Investigation

Status: investigation only; no Guest Activity embedding implementation is claimed.

Target: Android 14 / API 34, Samsung SM-A528B, no root, no Shizuku, no VirtualDisplay, no phone-visible top-level guest Activity.

## Findings from the current BlackBox launch path

The current source has three separate stages:

1. `ActivityStack` starts a proxy Activity through the host Context.
2. `ProxyActivity.onCreate()` immediately finishes and starts the target Intent.
3. `HCallbackProxy.handleLaunchActivity()` rewrites the framework launch record to the guest ActivityInfo/Intent. Android's ActivityThread then creates and attaches the guest Activity through its ordinary Activity launch path.

`AppInstrumentation` currently delegates `newActivity` and lifecycle callbacks, fixes package context/theme/orientation, but does not replace the guest Activity's Window or WindowManager.

`ProxyActivityRecord` currently carries only user, ActivityInfo, target Intent, and an activity-record Binder. It has no host surface token or window-session identity.

Therefore the current design cannot own the guest window inside MereviewSpace. A SurfaceControlViewHost helper by itself does not change this.

## Candidate paths and decision

### A. Move an already-attached DecorView into SurfaceControlViewHost

Not accepted as the first implementation.

The guest Activity's DecorView is created and attached through its Activity Window and WindowManager. Reparenting or passing that same View to a second ViewRoot/window host after attachment risks conflicting ViewRoot ownership, window tokens, insets, input channels, and lifecycle. A screenshot or copied View is not equivalent to the Activity's actual Window.

This path may be investigated only as a controlled experiment after the host window and detach semantics are proven. It must not be used as a production assumption.

### B. Replace the Activity WindowManager before its first decor addView

This is now the primary experimental implementation.

BlackBox's existing `AppInstrumentation.callActivityOnCreate()` is invoked after
`Activity.attach()`, but before the guest app's `Activity.onCreate()`. At this
point the Activity and PhoneWindow exist, while the decor root has not normally
been added to WindowManager yet. The prototype uses this timing to replace both
the Activity and Window `mWindowManager` references with a WindowManager proxy.
The proxy routes the Activity's real DecorView to `SurfaceControlViewHost.setView()`
and returns the resulting SurfacePackage to the MereviewSpace host through AIDL.

This is materially different from reparenting an already-attached DecorView:
the DecorView is intercepted at its first WindowManager addView call.

Required sequence:

1. Create a host-owned SurfaceControlViewHost session from a valid MereviewSpace host SurfaceView token.
2. Carry a stable guest-window-session handle through the BlackBox launch record, scoped to the guest task/activity.
3. Intercept the guest Activity's WindowManager before its first decor attachment.
4. Route the Activity's actual decor root through the SurfaceControlViewHost ViewRoot, rather than adding it to the phone's normal top-level WindowManager.
5. Preserve Activity Window callbacks, insets, focus, input channel, IME, configuration, and lifecycle.
6. Intercept secondary windows (Dialog, PopupWindow, menus) and route them into the same guest session or explicitly reject them without leaking onto the phone display.

The interception point must be proven on the exact Android 14 framework path.
The current prototype changes the WindowManager references in
`callActivityOnCreate()`, before the guest's own `onCreate()` and before the
Activity is made visible. It must be verified that no earlier framework path
adds the decor root, and that both Activity and PhoneWindow use the replacement
manager when `makeVisible()` runs.

### C. TaskFragment / ActivityView

Not selected as the no-privilege baseline.

The device may expose TaskFragment APIs, but class/method presence is not proof that an ordinary app can create and embed arbitrary tasks. The diagnostic probe checks organizer registration and the MANAGE_ACTIVITY_TASKS permission separately. A privileged/system-only embedding path does not meet the requirement that Mereview work without root/Shizuku or privileged installation.

### D. Keep normal Activity and capture/reparent its display

Rejected. It would leave Android's top-level Activity/window manager in control and would not meet the MereviewSpace ownership requirement.

## Prototype implementation now present on this branch

- `IGuestSurfacePackageListener.aidl`: returns the SurfacePackage to the host app and reports release/error events.
- `GuestActivityWindowBridge`: reads host token/display/bounds/callback extras, creates a host-token SurfaceControlViewHost, replaces Activity and PhoneWindow WindowManager references, routes the real DecorView's first addView to setView, handles relayout/removal, and restores original manager references.
- `AppInstrumentation`: installs the bridge before the guest app's own onCreate and closes it during Activity destruction.
- `HCallbackProxy`: propagates the host-session Binder extras to later guest Activity launches in the same guest process.

The prototype deliberately rejects secondary windows submitted through the routed Activity WindowManager. Dialog/PopupWindow handling, host-side AIDL integration, lifecycle transitions between multiple Activities, focus/IME, Back, and configuration changes remain unproven. This is not yet a complete runtime.

## Proof gates

1. **Host surface:** the safe host-token SurfaceControlViewHost probe builds and renders a real View; touch reaches it. Stop on any system-process crash.
2. **Window interception:** log proves the guest decor's first window add is intercepted before WindowManagerGlobal creates a phone-visible ViewRoot.
3. **Single Activity containment:** actual guest Activity decor renders inside MereviewSpace; no guest Activity window appears on the phone.
4. **Lifecycle/input:** focus, touch, keyboard composition, Back, pause/resume, resize, rotation/configuration and destroy/relaunch all work.
5. **Secondary windows:** dialogs, popups, menus and permission prompts are contained or explicitly handled.
6. **Compatibility:** multi-Activity app, WebView app, then Maps/Play Services as a separate compatibility gate.

A gate passes only with device evidence (logcat plus visible behavior); compilation alone does not pass it.

## Immediate next engineering step

Inspect Android 14's exact `ActivityThread.performLaunchActivity`, `Activity.attach`, `PhoneWindow.setWindowManager`, `WindowManagerImpl.addView`, and `WindowManagerGlobal.addView` path against the device build. Then prototype the earliest safe interception point in a throwaway branch/test harness. Do not change the existing guest launch path until the interception can be demonstrated without adding a top-level guest window.

## Safety constraints

- Never re-enable the WWM constructor/explicit-parent combination that was associated with repeated SurfaceFlinger crashes on SM-A528B.
- Do not run the old WWM-backed APK.
- Do not claim Guest Activity embedding based on a synthetic View probe, a top-level Activity, a VirtualDisplay, or a screenshot.
- Do not merge into Mereview production until containment and lifecycle gates pass.
