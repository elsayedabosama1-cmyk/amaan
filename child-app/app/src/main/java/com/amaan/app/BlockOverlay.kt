package com.amaan.app

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * The full screen cover shown over a blocked app.
 *
 * It is an overlay window (TYPE_APPLICATION_OVERLAY from Android 8, the older phone type below it),
 * it takes touches so the app underneath cannot be used, and it is only ever added by the service
 * that also holds the foreground notification.
 */
class BlockOverlay(private val ctx: Context) {

    private var windowManager: WindowManager? = null
    private var view: View? = null
    private var nameView: TextView? = null
    private var timerView: TextView? = null
    private var showingPackage: String? = null

    fun isShowing(): Boolean = view != null

    fun shownPackage(): String? = showingPackage

    fun show(pkg: String, label: String, until: Long, now: Long) {
        if (view != null) {
            showingPackage = pkg
            update(label, until, now)
            return
        }
        if (!AppBlockPermissions.canDrawOverlays(ctx)) return

        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val root = build(label)
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE,
        ).apply { gravity = Gravity.TOP or Gravity.START }

        runCatching { wm.addView(root, params) }
            .onSuccess {
                windowManager = wm
                view = root
                showingPackage = pkg
                update(label, until, now)
            }
    }

    fun hide() {
        val wm = windowManager
        val v = view
        view = null
        windowManager = null
        nameView = null
        timerView = null
        showingPackage = null
        if (wm != null && v != null) runCatching { wm.removeView(v) }
    }

    private fun update(label: String, until: Long, now: Long) {
        nameView?.text = label
        timerView?.text = when {
            until == 0L -> "لحد ما ولي الأمر يلغي الحجب"
            until <= now -> "خلص الوقت"
            else -> {
                val left = until - now
                String.format(Locale.US, "فاضل %d:%02d", left / 60_000L, (left / 1000L) % 60L)
            }
        }
    }

    private fun build(label: String): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F20B0F0C"))
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        root.addView(TextView(ctx).apply {
            text = "أمان"
            setTextColor(Color.parseColor("#7FD1AE"))
            textSize = 16f
        })
        nameView = TextView(ctx).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 26f
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(10))
        }
        root.addView(nameView)
        root.addView(TextView(ctx).apply {
            text = "التطبيق موقوف"
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
        })
        timerView = TextView(ctx).apply {
            setTextColor(Color.parseColor("#B9C4BD"))
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(6))
        }
        root.addView(timerView)
        root.addView(TextView(ctx).apply {
            text = "الحجب بيتحكم فيه ولي الأمر من تطبيق أمان."
            setTextColor(Color.parseColor("#8C978F"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, 0)
        })
        return root
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), ctx.resources.displayMetrics
    ).toInt()
}
