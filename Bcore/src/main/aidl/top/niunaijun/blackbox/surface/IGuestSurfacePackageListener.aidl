package top.niunaijun.blackbox.surface;

import android.view.SurfaceControlViewHost;

/**
 * Host-process callback for a guest Activity's windowless SurfacePackage.
 * The host must attach the received package to its MereviewSpace SurfaceView.
 */
oneway interface IGuestSurfacePackageListener {
    void onSurfacePackageReady(in SurfaceControlViewHost.SurfacePackage surfacePackage);
    void onGuestWindowReleased();
    void onGuestWindowError(String message);
}
