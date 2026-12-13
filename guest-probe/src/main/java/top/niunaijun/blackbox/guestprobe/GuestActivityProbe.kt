package top.niunaijun.blackbox.guestprobe

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Real Activity target for the Guest DecorView embedding proof. */
class GuestActivityProbe : Activity() {
    private var taps = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.rgb(20, 48, 70))
        }
        val title = TextView(this).apply {
            text = "GUEST ACTIVITY — EMBEDDED"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val status = TextView(this).apply {
            text = "onCreate reached"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val input = EditText(this).apply {
            isFocusableInTouchMode = true\n            hint = "Tap here to test IME"
            setSingleLine(true)
            setTextColor(Color.BLACK)
            setHintTextColor(0xFF607D8B.toInt())\n            setOnFocusChangeListener { _, hasFocus -> Log.i(TAG, "Guest EditText focus changed: $hasFocus") }
        }
        val touch = Button(this).apply {
            text = "Guest touch test"
            setOnClickListener {
                taps += 1
                status.text = "Guest Activity touch count: $taps"
                Log.i(TAG, "Guest touch received: $taps")
            }
        }
        val back = Button(this).apply {
            text = "Finish Guest Activity"
            setOnClickListener { Log.w(TAG, "Guest Finish button tapped; calling finish()"); finish() }
        }
        root.addView(title, matchWrap())
        root.addView(status, matchWrap())
        root.addView(input, matchWrap())
        root.addView(touch, matchWrap())
        root.addView(back, matchWrap())
        setContentView(root)\n        input.requestFocus()

        Log.i(TAG, "Guest Activity onCreate: " + javaClass.name)
    }

    override fun onResume() {
        super.onResume()
        Log.i(TAG, "Guest Activity onResume")
    }

    override fun onPause() {
        Log.i(TAG, "Guest Activity onPause")
        super.onPause()
    }

    override fun onDestroy() {
        Log.e(TAG, "Guest Activity onDestroy; isFinishing=$isFinishing changingConfig=$isChangingConfigurations")
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        Log.i(TAG, "Guest Activity Back pressed")
        super.onBackPressed()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply {
        topMargin = (10 * resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val TAG = "GuestActivityProbe"
    }
}
