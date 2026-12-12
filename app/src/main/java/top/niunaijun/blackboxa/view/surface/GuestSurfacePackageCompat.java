package top.niunaijun.blackboxa.view.surface;

import android.view.SurfaceView;

/** Java boundary for SurfaceView APIs whose framework nullability varies by SDK. */
public final class GuestSurfacePackageCompat {
    private GuestSurfacePackageCompat() {
    }

    @SuppressWarnings({"ConstantConditions", "DataFlowIssue"})
    public static void clear(SurfaceView surfaceView) {
        if (surfaceView != null) {
            surfaceView.setChildSurfacePackage(null);
        }
    }
}
