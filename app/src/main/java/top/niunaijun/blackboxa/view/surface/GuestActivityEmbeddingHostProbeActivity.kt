package top.niunaijun.blackboxa.view.surface

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.SurfaceControlViewHost
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.surface.GuestActivityWindowBridge
import top.niunaijun.blackbox.surface.IGuestSurfacePackageListener

/** Host-side proof screen for a real cloned Guest Activity. */
class GuestActivityEmbeddingHostProbeActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var hostSurface: SurfaceView
    private lateinit var status: TextView
    private lateinit var launchButton: Button
    private var hostReady = false
    private var surfaceListener: IGuestSurfacePackageListener? = null
    @Volatile private var launchRequestInFlight = false
    @Volatile private var guestWindowActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        status = TextView(this).apply {
            text = "Waiting for host SurfaceView..."
            textSize = 14f
            setPadding(16, 12, 16, 12)
        }
        hostSurface = SurfaceView(this).apply { setZOrderOnTop(true) }
        launchButton = Button(this).apply {
            text = "Launch Guest Activity"
            isEnabled = false
            setOnClickListener { launchGuestActivity() }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(hostSurface, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ))
            addView(launchButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(root)
        hostSurface.holder.addCallback(this)

        surfaceListener = object : IGuestSurfacePackageListener.Stub() {
            override fun onSurfacePackageReady(payload: Bundle) {
                Log.i(TAG, "CALLBACK onSurfacePackageReady; launchInFlight=$launchRequestInFlight guestActive=$guestWindowActive")
                val pkg = if (Build.VERSION.SDK_INT >= 33) {
                    payload.getParcelable(
                        "surface_package",
                        SurfaceControlViewHost.SurfacePackage::class.java
                    )
                } else {
                    @Suppress("DEPRECATION")
                    (payload.getParcelable("surface_package") as? SurfaceControlViewHost.SurfacePackage)
                }
                if (pkg == null) {
                    runOnUiThread { status.text = "FAIL: callback contained no SurfacePackage" }
                    return
                }
                hostSurface.post {
                    hostSurface.setChildSurfacePackage(pkg)
                    launchRequestInFlight = false
                    guestWindowActive = true
                    launchButton.isEnabled = false
                    status.text = "PASS: real Guest Activity SurfacePackage attached. Test touch and IME."
                    Log.i(TAG, "Guest Activity SurfacePackage attached to host SurfaceView")
                }
            }

            override fun onGuestWindowReleased() {
                Log.w(TAG, "CALLBACK onGuestWindowReleased; launchInFlight=$launchRequestInFlight guestActive=$guestWindowActive")
                hostSurface.post {
                    GuestSurfacePackageCompat.clear(hostSurface)
                    guestWindowActive = false
                    launchRequestInFlight = false
                    updateHostReady()
                    status.text = "Guest window released. Host SurfaceView remains active."
                }
            }

            override fun onGuestWindowError(message: String) {
                Log.e(TAG, "CALLBACK onGuestWindowError: $message")
                hostSurface.post {
                    guestWindowActive = false
                    launchRequestInFlight = false
                    updateHostReady()
                    status.text = "FAIL: $message"
                }
                Log.e(TAG, "Guest window error: $message")
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = updateHostReady()

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
        updateHostReady()

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Log.w(TAG, "HOST SurfaceView surfaceDestroyed; guestActive=$guestWindowActive launchInFlight=$launchRequestInFlight")
        hostReady = false
        launchButton.isEnabled = false
        status.text = "Host SurfaceView destroyed."
    }

    private fun updateHostReady() {
        hostReady = hostSurface.isAttachedToWindow
                && hostSurface.width > 0
                && hostSurface.height > 0
                && hostSurface.hostToken != null
                && hostSurface.display != null
        launchButton.isEnabled = hostReady && !launchRequestInFlight && !guestWindowActive
        status.text = if (hostReady) {
            "PASS: host token/display/bounds ready. Clone Guest Activity Probe into BlackBox user 0 first."
        } else {
            "Waiting for valid host token and measured SurfaceView bounds..."
        }
    }

    private fun launchGuestActivity() {
        Log.i(TAG, "HOST launch tapped; hostReady=$hostReady launchInFlight=$launchRequestInFlight guestActive=$guestWindowActive")
        if (launchRequestInFlight || guestWindowActive) return
        if (!hostReady) {
            status.text = "FAIL: host SurfaceView is not ready."
            return
        }
        val listener = surfaceListener
        val token = hostSurface.hostToken
        val display = hostSurface.display
        if (listener == null || token == null || display == null) {
            status.text = "FAIL: missing host token, display, or callback."
            return
        }

        val guestIntent = Intent().setComponent(
            ComponentName(
                GUEST_PACKAGE,
                "top.niunaijun.blackbox.guestprobe.GuestActivityProbe"
            )
        )
        val hostExtras = Bundle().apply {
            putBinder(GuestActivityWindowBridge.EXTRA_HOST_TOKEN, token)
            putBinder(GuestActivityWindowBridge.EXTRA_SURFACE_LISTENER, listener.asBinder())
            putInt(GuestActivityWindowBridge.EXTRA_HOST_DISPLAY_ID, display.displayId)
            putInt(GuestActivityWindowBridge.EXTRA_HOST_WIDTH, hostSurface.width)
            putInt(GuestActivityWindowBridge.EXTRA_HOST_HEIGHT, hostSurface.height)
        }
        guestIntent.putExtras(hostExtras)
        launchRequestInFlight = true
        launchButton.isEnabled = false
        status.text = "Dispatching Guest Activity request... Host screen will remain responsive."
        // startActivity() is a synchronous Binder call in this BlackBox build.
        // Never run it on the Host Activity UI thread: process startup or guest
        // lifecycle work can otherwise freeze the entire test screen.
        Thread({
            try {
                Log.i(TAG, "Dispatching explicit guest component: ${guestIntent.component}")
                BlackBoxCore.getBActivityManager().startActivity(guestIntent, 0)
                Log.i(TAG, "Guest Activity start request returned from virtual ActivityManager")
                runOnUiThread {
                    if (!isFinishing) {
                        status.text = "Request accepted by ActivityManager. Waiting for Guest window SurfacePackage..."
                    }
                }
            } catch (error: Throwable) {
                Log.e(TAG, "Unable to launch Guest Activity Probe", error)
                runOnUiThread {
                    if (!isFinishing) {
                        launchRequestInFlight = false
                        launchButton.isEnabled = hostReady
                        status.text = "FAIL: " + error.javaClass.simpleName + ": " + error.message
                    }
                }
            }
        }, "GuestActivityLaunch").start()
    }

    override fun onPause() {
        Log.w(TAG, "HOST onPause; finishing=$isFinishing guestActive=$guestWindowActive launchInFlight=$launchRequestInFlight")
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        Log.i(TAG, "HOST onResume; finishing=$isFinishing guestActive=$guestWindowActive launchInFlight=$launchRequestInFlight")
    }

    override fun onDestroy() {
        Log.e(TAG, "HOST onDestroy; finishing=$isFinishing changingConfig=$isChangingConfigurations guestActive=$guestWindowActive")
        try {
            GuestSurfacePackageCompat.clear(hostSurface)
        } catch (_: Throwable) {
        }
        surfaceListener = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "GuestActivityHostProbe"
        private const val GUEST_PACKAGE = "top.niunaijun.blackbox.guestprobe"
    }
}
