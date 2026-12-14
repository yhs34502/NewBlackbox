package top.niunaijun.blackbox.surface;

import android.app.Activity;
import android.content.Intent;
import android.content.Context;
import android.content.ContextWrapper;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import android.view.Display;
import android.view.SurfaceControlViewHost;
import android.view.View;
import android.view.WindowManager;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import top.niunaijun.blackbox.utils.Reflector;

/**
 * Experimental owner for one guest Activity's real DecorView.
 *
 * The host app supplies a SurfaceView host token and an AIDL callback in the
 * launch Intent. The guest process creates the SurfaceControlViewHost and
 * returns its SurfacePackage to the host process.
 *
 * This is deliberately single-window only. Dialog/PopupWindow routing is not
 * claimed by this bridge and remains a separate compatibility gate.
 */
public final class GuestActivityWindowBridge implements AutoCloseable {
    public static final String EXTRA_HOST_TOKEN =
            "top.niunaijun.blackbox.extra.GUEST_HOST_TOKEN";
    public static final String EXTRA_HOST_DISPLAY_ID =
            "top.niunaijun.blackbox.extra.GUEST_HOST_DISPLAY_ID";
    public static final String EXTRA_HOST_WIDTH =
            "top.niunaijun.blackbox.extra.GUEST_HOST_WIDTH";
    public static final String EXTRA_HOST_HEIGHT =
            "top.niunaijun.blackbox.extra.GUEST_HOST_HEIGHT";
    public static final String EXTRA_SURFACE_LISTENER =
            "top.niunaijun.blackbox.extra.GUEST_SURFACE_LISTENER";

    private static final String TAG = "GuestActivityWindow";
    private static volatile Bundle sHostSessionExtras;

    /** Remember the host session so subsequent guest Activities inherit it. */
    public static void rememberHostSession(Intent intent) {
        if (intent == null || intent.getExtras() == null) return;
        Bundle extras = intent.getExtras();
        if (!extras.containsKey(EXTRA_HOST_TOKEN)
                || !extras.containsKey(EXTRA_SURFACE_LISTENER)) return;
        Bundle copy = new Bundle();
        copy.putBinder(EXTRA_HOST_TOKEN, extras.getBinder(EXTRA_HOST_TOKEN));
        copy.putBinder(EXTRA_SURFACE_LISTENER, extras.getBinder(EXTRA_SURFACE_LISTENER));
        copy.putInt(EXTRA_HOST_DISPLAY_ID,
                extras.getInt(EXTRA_HOST_DISPLAY_ID, Display.DEFAULT_DISPLAY));
        copy.putInt(EXTRA_HOST_WIDTH, extras.getInt(EXTRA_HOST_WIDTH, 0));
        copy.putInt(EXTRA_HOST_HEIGHT, extras.getInt(EXTRA_HOST_HEIGHT, 0));
        sHostSessionExtras = copy;
    }

    /** Carry the same MereviewSpace host session into the next guest Activity. */
    public static void propagateHostSession(Intent target) {
        if (target == null) return;
        Bundle session = sHostSessionExtras;
        if (session == null || target.hasExtra(EXTRA_HOST_TOKEN)) return;
        Bundle propagated = new Bundle();
        propagated.putBinder(EXTRA_HOST_TOKEN, session.getBinder(EXTRA_HOST_TOKEN));
        propagated.putBinder(EXTRA_SURFACE_LISTENER, session.getBinder(EXTRA_SURFACE_LISTENER));
        propagated.putInt(EXTRA_HOST_DISPLAY_ID,
                session.getInt(EXTRA_HOST_DISPLAY_ID, Display.DEFAULT_DISPLAY));
        propagated.putInt(EXTRA_HOST_WIDTH, session.getInt(EXTRA_HOST_WIDTH, 0));
        propagated.putInt(EXTRA_HOST_HEIGHT, session.getInt(EXTRA_HOST_HEIGHT, 0));
        target.putExtras(propagated);
    }

    public static void clearHostSession() {
        sHostSessionExtras = null;
    }

    /** Report setup failures to the host screen instead of leaving it waiting silently. */
    public static void notifyHostError(Intent intent, Throwable error) {
        if (intent == null || intent.getExtras() == null) return;
        IBinder binder = intent.getExtras().getBinder(EXTRA_SURFACE_LISTENER);
        IGuestSurfacePackageListener callback =
                IGuestSurfacePackageListener.Stub.asInterface(binder);
        if (callback == null) return;
        String message = error == null ? "Unknown guest window setup error"
                : error.getClass().getSimpleName() + ": " + error.getMessage();
        try {
            callback.onGuestWindowError(message);
        } catch (Throwable callbackError) {
            Log.e(TAG, "Unable to report guest window setup error to host", callbackError);
        }
    }
    private final Activity activity;
    private final SurfaceControlViewHost viewHost;
    private final IGuestSurfacePackageListener listener;
    private final IBinder listenerBinder;
    private final IBinder.DeathRecipient deathRecipient;
    private final WindowManager originalActivityWindowManager;
    private final WindowManager originalWindowWindowManager;
    private final WindowManager routedWindowManager;
    private View decorView;
    private boolean closed;
    private boolean resourcesReleased;

    private GuestActivityWindowBridge(
            Activity activity,
            SurfaceControlViewHost viewHost,
            IGuestSurfacePackageListener listener,
            IBinder listenerBinder,
            WindowManager originalActivityWindowManager,
            WindowManager originalWindowWindowManager,
            WindowManager routedWindowManager,
            IBinder.DeathRecipient deathRecipient) {
        this.activity = activity;
        this.viewHost = viewHost;
        this.listener = listener;
        this.listenerBinder = listenerBinder;
        this.originalActivityWindowManager = originalActivityWindowManager;
        this.originalWindowWindowManager = originalWindowWindowManager;
        this.routedWindowManager = routedWindowManager;
        this.deathRecipient = deathRecipient;
    }

    /**
     * Installs the bridge before guest onCreate executes. Returns null when the
     * launch Intent does not contain MereviewSpace host-session extras.
     */
    public static GuestActivityWindowBridge installIfRequested(Activity activity) {
        if (activity == null || activity.getIntent() == null) return null;
        Intent intent = activity.getIntent();
        Bundle extras = intent.getExtras();
        if (extras == null || !extras.containsKey(EXTRA_HOST_TOKEN)
                || !extras.containsKey(EXTRA_SURFACE_LISTENER)) {
            return null;
        }
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            throw new UnsupportedOperationException("Guest Activity embedding requires API 30+");
        }

        IBinder hostToken = extras.getBinder(EXTRA_HOST_TOKEN);
        IBinder listenerBinder = extras.getBinder(EXTRA_SURFACE_LISTENER);
        if (hostToken == null || listenerBinder == null) {
            throw new IllegalStateException("Guest host token or SurfacePackage callback is null");
        }

        rememberHostSession(intent);
        IGuestSurfacePackageListener listener =
                IGuestSurfacePackageListener.Stub.asInterface(listenerBinder);
        if (listener == null) {
            throw new IllegalStateException("Unable to resolve guest SurfacePackage callback");
        }

        int displayId = extras.getInt(EXTRA_HOST_DISPLAY_ID, Display.DEFAULT_DISPLAY);
        DisplayManager displayManager =
                (DisplayManager) activity.getSystemService(Activity.DISPLAY_SERVICE);
        Display display = displayManager == null ? null : displayManager.getDisplay(displayId);
        if (display == null) {
            throw new IllegalStateException("Guest host display is unavailable: " + displayId);
        }

        int width = extras.getInt(EXTRA_HOST_WIDTH, 0);
        int height = extras.getInt(EXTRA_HOST_HEIGHT, 0);
        if (width <= 0 || height <= 0) {
            throw new IllegalStateException("Guest host bounds must be positive");
        }

        // SurfaceControlViewHost.addWindowToken() casts the WINDOW_SERVICE from
        // its ViewRoot context to the framework WindowManagerImpl class. BlackBox
        // replaces the guest Activity's service with a dynamic proxy, so passing
        // the Activity directly causes ClassCastException on Android 14.
        // A dedicated WindowContext owns a framework WindowManagerImpl while
        // preserving the guest package/resources for the embedded View hierarchy.
        Log.i(TAG, "Guest window setup: display=" + displayId + " bounds=" + width + "x" + height);
        Context surfaceHostContext = createSurfaceHostContext(activity);
        Log.i(TAG, "Creating SurfaceControlViewHost with host token");
        SurfaceControlViewHost viewHost =
                new SurfaceControlViewHost(surfaceHostContext, display, hostToken);
        Log.i(TAG, "SurfaceControlViewHost created successfully");
        WindowManager originalActivityWm = activity.getWindowManager();
        WindowManager originalWindowWm = activity.getWindow().getWindowManager();
        final GuestActivityWindowBridge[] holder = new GuestActivityWindowBridge[1];

        WindowManager routed = (WindowManager) Proxy.newProxyInstance(
                WindowManager.class.getClassLoader(),
                new Class<?>[]{WindowManager.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("addView".equals(name) && args != null && args.length >= 2
                            && args[0] instanceof View) {
                        View view = (View) args[0];
                        if (view != activity.getWindow().getDecorView()) {
                            throw new UnsupportedOperationException(
                                    "Only the guest Activity DecorView may use the embedded window");
                        }
                        WindowManager.LayoutParams params = (WindowManager.LayoutParams) args[1];
                        int w = params.width > 0 ? params.width : width;
                        int h = params.height > 0 ? params.height : height;
                        Log.i(TAG, "Guest DecorView addView intercepted; calling SurfaceControlViewHost.setView " + w + "x" + h);
                        try {
                            viewHost.setView(view, w, h);
                        } catch (Throwable setViewError) {
                            Log.e(TAG, "SurfaceControlViewHost.setView failed", setViewError);
                            try { listener.onGuestWindowError("setView failed: "
                                    + setViewError.getClass().getSimpleName() + ": "
                                    + setViewError.getMessage()); } catch (Throwable ignored) { }
                            throw setViewError;
                        }
                        Log.i(TAG, "SurfaceControlViewHost.setView returned successfully");
                        holder[0].decorView = view;
                        try {
                            Bundle payload = new Bundle();
                            payload.putParcelable("surface_package", viewHost.getSurfacePackage());
                            Log.i(TAG, "Delivering SurfacePackage to host callback");
                            listener.onSurfacePackageReady(payload);
                            Log.i(TAG, "Guest SurfacePackage callback submitted");
                        } catch (Throwable callbackError) {
                            Log.e(TAG, "Unable to deliver guest SurfacePackage", callbackError);
                            viewHost.release();
                            throw callbackError;
                        }
                        return null;
                    }
                    if ("updateViewLayout".equals(name) && args != null && args.length >= 2
                            && args[0] == holder[0].decorView) {
                        WindowManager.LayoutParams params = (WindowManager.LayoutParams) args[1];
                        viewHost.relayout(
                                params.width > 0 ? params.width : width,
                                params.height > 0 ? params.height : height);
                        return null;
                    }
                    if (("removeView".equals(name) || "removeViewImmediate".equals(name))
                            && args != null && args.length >= 1
                            && args[0] == holder[0].decorView) {
                        Log.w(TAG, "Guest DecorView removal intercepted: " + name
                                + "; activityFinishing=" + activity.isFinishing()
                                + "; activityDestroyed=" + activity.isDestroyed(),
                                new Throwable("Guest DecorView removal call site"));
                        // WindowManagerGlobal may call removeView before or
                        // during ActivityThread's destroy cleanup. Release the
                        // embedded surface now, but keep this routed manager
                        // installed until AppInstrumentation posts close() after
                        // ActivityThread has finished its own DecorView removal.
                        holder[0].releaseSurfaceResources();
                        return null;
                    }
                    if (args != null && args.length > 0 && args[0] instanceof View
                            && ("addView".equals(name) || "updateViewLayout".equals(name))) {
                        throw new UnsupportedOperationException(
                                "Secondary guest windows are not yet supported by the embedded bridge");
                    }
                    try {
                        return method.invoke(originalActivityWm, args);
                    } catch (InvocationTargetException e) {
                        throw e.getTargetException();
                    }
                });

        final GuestActivityWindowBridge[] bridgeHolder = holder;
        IBinder.DeathRecipient deathRecipient = () -> {
            GuestActivityWindowBridge bridge = bridgeHolder[0];
            clearHostSession();
            if (bridge != null) {
                activity.runOnUiThread(bridge::close);
            } else {
                viewHost.release();
            }
        };

        GuestActivityWindowBridge bridge = new GuestActivityWindowBridge(
                activity, viewHost, listener, listenerBinder,
                originalActivityWm, originalWindowWm, routed, deathRecipient);
        holder[0] = bridge;
        try {
            listenerBinder.linkToDeath(deathRecipient, 0);
            Reflector.on(Activity.class).bind(activity).field("mWindowManager").set(routed);
            Reflector.on(activity.getWindow().getClass())
                    .bind(activity.getWindow()).field("mWindowManager").set(routed);
            Log.i(TAG, "Guest Activity WindowManager routed before guest onCreate");
            return bridge;
        } catch (Throwable t) {
            try { listenerBinder.unlinkToDeath(deathRecipient, 0); } catch (Throwable ignored) { }
            viewHost.release();
            throw new IllegalStateException("Unable to install guest Activity window bridge", t);
        }
    }

    private static Context createSurfaceHostContext(Activity activity) {
        Context windowContext = activity.createWindowContext(
                WindowManager.LayoutParams.TYPE_APPLICATION, null);
        Object windowManager = windowContext.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager == null
                || !"android.view.WindowManagerImpl".equals(windowManager.getClass().getName())) {
            String actual = windowManager == null ? "null" : windowManager.getClass().getName();
            throw new IllegalStateException(
                    "SurfaceControlViewHost requires framework WindowManagerImpl; got " + actual);
        }
        Log.i(TAG, "Surface host WindowContext uses framework WindowManagerImpl");
        return new ContextWrapper(windowContext) {
            @Override
            public Object getSystemService(String name) {
                if (Context.WINDOW_SERVICE.equals(name)) {
                    return windowManager;
                }
                return super.getSystemService(name);
            }
        };
    }

    /** Release the SurfaceControlViewHost once without restoring Activity fields. */
    private void releaseSurfaceResources() {
        if (resourcesReleased) return;
        resourcesReleased = true;
        try { listenerBinder.unlinkToDeath(deathRecipient, 0); } catch (Throwable ignored) { }
        try { viewHost.release(); } catch (Throwable t) {
            Log.w(TAG, "SurfaceControlViewHost release failed", t);
        }
        try {
            listener.onGuestWindowReleased();
        } catch (Throwable t) {
            Log.w(TAG, "Unable to notify host that guest window was released", t);
        }
        Log.i(TAG, "Guest Activity window surface resources released");
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            Reflector.on(Activity.class).bind(activity)
                    .field("mWindowManager").set(originalActivityWindowManager);
            Reflector.on(activity.getWindow().getClass())
                    .bind(activity.getWindow()).field("mWindowManager")
                    .set(originalWindowWindowManager);
        } catch (Throwable t) {
            Log.w(TAG, "Unable to restore Activity WindowManager", t);
        }
        releaseSurfaceResources();
        Log.i(TAG, "Guest Activity window session closed after framework teardown");
    }
}
