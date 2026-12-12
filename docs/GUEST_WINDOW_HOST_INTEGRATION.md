# MereviewSpace Host Integration Contract

Status: experimental API contract for the `feature/mereview-guest-activity-window-runtime` branch.
The host-side MereviewSpace integration is not yet present in the Mereview app repository.

## Preconditions

- Android 11 / API 30 or later.
- MereviewSpace owns an attached, measured `SurfaceView` on the target display.
- The `SurfaceView` must already be attached and have positive width/height.
- Keep the callback Binder object alive for the whole guest window session.
- The guest process must receive the following extras on the first guest Activity launch.

## Launch extras

| Key | Type | Meaning |
|---|---|---|
| `GuestActivityWindowBridge.EXTRA_HOST_TOKEN` | `IBinder` | `SurfaceView.getHostToken()` |
| `GuestActivityWindowBridge.EXTRA_HOST_DISPLAY_ID` | `int` | Host `SurfaceView.getDisplay().getDisplayId()` |
| `GuestActivityWindowBridge.EXTRA_HOST_WIDTH` | `int` | Current host `SurfaceView.getWidth()` |
| `GuestActivityWindowBridge.EXTRA_HOST_HEIGHT` | `int` | Current host `SurfaceView.getHeight()` |
| `GuestActivityWindowBridge.EXTRA_SURFACE_LISTENER` | `IBinder` | `IGuestSurfacePackageListener.Stub.asBinder()` |

The initial host bounds are required because a guest Activity's first window
layout parameters may be `MATCH_PARENT` rather than pixel dimensions.

## Host callback

Implement `IGuestSurfacePackageListener.Stub` in the MereviewSpace process.
In `onSurfacePackageReady(Bundle payload)`, read the framework Parcelable
under `surface_package` and attach it to the MereviewSpace host SurfaceView
on the UI thread:

```kotlin
override fun onSurfacePackageReady(payload: Bundle) {
    val pkg = payload.getParcelable(
        "surface_package",
        SurfaceControlViewHost.SurfacePackage::class.java
    ) ?: return

    hostSurface.post {
        hostSurface.setChildSurfacePackage(pkg)
    }
}

override fun onGuestWindowReleased() {
    hostSurface.post {
        GuestSurfacePackageCompat.clear(hostSurface)
    }
}

override fun onGuestWindowError(message: String) {
    Log.e("MereviewSpace", message)
}
```

## Required validation

1. Verify the host token is non-null only after the host SurfaceView is attached.
2. Launch one simple guest Activity with these extras.
3. Confirm the callback receives a non-null SurfacePackage.
4. Confirm the real guest Activity decor is visible inside MereviewSpace and no
   guest Activity appears as a top-level phone window.
5. Verify touch reaches the guest Activity.
6. Verify Back, IME composition, focus, resize, rotation, pause/resume, and
   Activity finish/relaunch.
7. Verify dialogs, PopupWindow, menus, and permission prompts. These are not
   covered by the current single-window prototype and must not be assumed safe.

Do not ship or merge the bridge until all relevant gates pass on Samsung SM-A528B
running Android 14. A successful APK build is not a substitute for this device
validation.
