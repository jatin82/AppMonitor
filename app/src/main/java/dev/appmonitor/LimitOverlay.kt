package dev.appmonitor

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

internal class LimitOverlay(private val context: Context) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private var showing: String? = null

    fun show(app: AppChoice, minutes: Int) {
        if (showing == app.pkg) return
        hide()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(28, 32, 38))
            val inset = (24 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
            isClickable = true
        }
        fun text(value: String, size: Float) = TextView(context).apply {
            text = value
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        panel.addView(text(context.getString(R.string.block_title, app.label), 26f))
        panel.addView(text(context.getString(R.string.block_detail, minutes), 18f))
        panel.addView(Button(context).apply {
            setText(R.string.home)
            setOnClickListener {
                context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.OPAQUE,
        )
        windows.addView(panel, params)
        view = panel
        showing = app.pkg
    }

    fun hide() {
        view?.let(windows::removeViewImmediate)
        view = null
        showing = null
    }
}
