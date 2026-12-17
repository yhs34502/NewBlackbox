package top.niunaijun.blackbox.surface;

import android.os.Bundle;

/**
 * Host-process callback for a guest Activity's windowless SurfacePackage.
 * Bundle carries the framework SurfacePackage as a Parcelable so AIDL does
 * not need a generated binding for the nested framework class.
 */
oneway interface IGuestSurfacePackageListener {
    void onSurfacePackageReady(in Bundle payload);
    void onGuestWindowReleased();
    void onGuestWindowError(String message);
}
