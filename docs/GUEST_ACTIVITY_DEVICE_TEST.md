# Guest Activity Device Test — Samsung SM-A528B

This test exercises an actual Activity from a separately installed and cloned APK.
It is not the synthetic View probe.

## Artifacts

The Guest Activity Runtime CI publishes:

- `guest-runtime-debug-apk`: BlackBox host APK.
- `guest-activity-probe-apk`: standalone sample APK to clone into BlackBox user 0.
- `guest-runtime-bcore-debug-aar`: Bcore debug AAR.

## Install and prepare

1. Install the BlackBox debug APK.
2. Install the Guest Activity Probe APK as a normal Android app.
3. Open BlackBox and clone **Guest Activity Probe** into virtual user 0 using the normal clone/import flow.
4. Do not enable root or Shizuku; this proof is intended to use the ordinary app path.

## Open the host SurfaceView probe

Launch the host screen from a PC with ADB:

```powershell
adb shell am start -n top.niunaijun.blackbox/top.niunaijun.blackboxa.view.surface.GuestActivityEmbeddingHostProbeActivity
```

Wait for the host screen to report that its SurfaceView token, display and bounds are ready, then press **Launch Guest Activity**.

## Expected result

- The host screen receives a non-null SurfacePackage callback.
- The blue Guest Activity Probe screen appears inside the host SurfaceView.
- The guest screen shows **GUEST ACTIVITY — EMBEDDED**.
- Tapping **Guest touch test** increments the count.
- Tapping the EditText opens the keyboard and allows text composition.
- Back and **Finish Guest Activity** close the guest window and return to the host screen.
- The guest Activity must not appear as a visible top-level phone window.

## Capture logs

Start this before pressing Launch Guest Activity:

```powershell
adb logcat -c
adb logcat -v time -s GuestActivityWindow GuestActivityHostProbe GuestActivityProbe HCallbackStub ActivityStack AndroidRuntime
```

Expected bridge messages include:

- `Guest Activity WindowManager routed to SurfaceControlViewHost`
- `Guest DecorView attached to SurfaceControlViewHost`
- `Guest Activity SurfacePackage attached to host SurfaceView`

If anything fails or the app crashes, capture the complete log:

```powershell
adb logcat -b all -d > guest-activity-device-test.log
```

## Pass/fail gates

| Gate | Pass condition |
|---|---|
| Real Activity | The sample APK's actual Activity decor is displayed |
| Containment | No guest top-level window appears on the phone |
| Touch | Embedded button receives taps |
| IME | Text entry and composition work |
| Back / finish | Activity closes without leaving a stale SurfacePackage |
| Re-entry | Guest Activity can be launched again |
| Safety | No SurfaceFlinger/system_server crash |

Dialogs, PopupWindow, menus, permission prompts, multi-Activity transitions,
rotation, and display resizing are additional gates; the first prototype is
single-window and must not be considered production-ready until these pass.

The current automation can compile and package the APKs. The Samsung device
test itself must be run on the physical SM-A528B; CI cannot substitute for it.
