package nafa.nekolabs.nekocore.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import nafa.nekolabs.nekocore.R
import nafa.nekolabs.nekocore.core.BoxCore
import nafa.nekolabs.nekocore.hook.GuestControl

/** iPhone-style floating "Assistive Touch" button that replaces the phone's navigation bar. */
class AssistiveService : Service() {
    private lateinit var wm: WindowManager
    private var button: View? = null
    private var panel: View? = null
    private lateinit var btnLp: WindowManager.LayoutParams

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startFg()
        if (!Settings.canDrawOverlays(this) || !BoxCore.get().flag("assistive")) { stopSelf(); return START_NOT_STICKY }
        if (button == null) showButton()
        return START_STICKY
    }

    override fun onDestroy() {
        closePanel()
        button?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        button = null
        super.onDestroy()
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("assistive", "Assistive Touch", NotificationManager.IMPORTANCE_MIN))
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "assistive") else Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_shield).setContentTitle("NekoCore Assistive Touch").setContentText("Floating button is active")
        startForeground(77, b.build())
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun params(w: Int, h: Int, focusable: Boolean) = WindowManager.LayoutParams(
        w, h,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun showButton() {
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val size = dp(54)
        val v = View(this)
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(150, 40, 40, 44))
            setStroke(dp(2), Color.argb(200, 255, 255, 255))
        }
        // inner dot, like the iPhone button
        val holder = android.widget.FrameLayout(this)
        holder.addView(v, android.widget.FrameLayout.LayoutParams(size, size))
        holder.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(230, 255, 255, 255)) }
        }, android.widget.FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        btnLp = params(size, size, false).apply {
            x = resources.displayMetrics.widthPixels - size - dp(4)
            y = resources.displayMetrics.heightPixels / 2
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        holder.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = btnLp.x; startY = btnLp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true
                    if (moved) { btnLp.x = startX + dx.toInt(); btnLp.y = startY + dy.toInt(); try { wm.updateViewLayout(holder, btnLp) } catch (_: Throwable) {} }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel() else snap(holder, size)
                }
            }
            true
        }
        holder.alpha = 0.85f
        try { wm.addView(holder, btnLp); button = holder } catch (t: Throwable) { stopSelf() }
    }

    private fun snap(v: View, size: Int) {
        val w = resources.displayMetrics.widthPixels
        btnLp.x = if (btnLp.x + size / 2 < w / 2) dp(4) else w - size - dp(4)
        try { wm.updateViewLayout(v, btnLp) } catch (_: Throwable) {}
    }

    private fun togglePanel() { if (panel == null) openPanel() else closePanel() }

    private fun closePanel() {
        panel?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        panel = null
    }

    private fun send(cmd: String) {
        sendBroadcast(Intent(GuestControl.ACTION).setPackage(packageName).putExtra("cmd", cmd))
    }

    private fun openPanel() {
        val dim = android.widget.FrameLayout(this)
        dim.setBackgroundColor(Color.argb(70, 0, 0, 0))
        dim.setOnClickListener { closePanel() }
        val grid = GridLayout(this).apply {
            columnCount = 3
            background = GradientDrawable().apply { setColor(Color.argb(235, 34, 34, 40)); cornerRadius = dp(26).toFloat() }
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        fun item(label: String, glyph: String, act: () -> Unit) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(10))
                setOnClickListener { closePanel(); act() }
            }
            c.addView(TextView(this).apply { text = glyph; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER })
            c.addView(TextView(this).apply { text = label; textSize = 11f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setSingleLine() })
            grid.addView(c, GridLayout.LayoutParams().apply { width = dp(84); height = dp(84) })
        }
        item("Back", "◀") { send("back") }
        item("NekoCore", "⌂") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        item("Close app", "✕") { send("close") }
        item("Exit to phone", "⏻") {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            stopSelf()
        }
        item("Hide button", "◌") { BoxCore.get().setFlag("assistive", false); stopSelf() }
        item("Settings", "⚙") {
            startActivity(Intent(this, FloatingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val root = android.widget.FrameLayout(this)
        root.addView(dim, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(grid, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val lp = params(-1, -1, true)
        lp.x = 0; lp.y = 0
        try { wm.addView(root, lp); panel = root } catch (_: Throwable) {}
    }
}
