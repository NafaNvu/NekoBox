package nafa.nekolabs.nekocore.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.Switch
import nafa.nekolabs.nekocore.core.BoxCore

/** Floating windows, Assistive Touch and navigation-bar hiding. */
class FloatingActivity : ThemedActivity() {
    private lateinit var col: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Floating & Assistive Touch"
        col = page()
        build()
    }

    override fun onResume() {
        super.onResume()
        if (::col.isInitialized) { col.removeAllViews(); build() }
    }

    private fun granted() = Settings.canDrawOverlays(this)

    private fun toggle(text: String, flag: String, extra: (Boolean) -> Unit = {}) {
        val core = BoxCore.get()
        col.addView(Switch(this).apply {
            this.text = text; textSize = 15f
            isChecked = core.flag(flag)
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, on ->
                if (on && !granted()) { isChecked = false; toast("Grant the overlay permission first"); return@setOnCheckedChangeListener }
                core.setFlag(flag, on); extra(on)
            }
        })
    }

    private fun build() {
        col.label("Floating & Assistive Touch", 20f, true)
        col.label("Overlay permission: " + if (granted()) "GRANTED" else "NOT granted", bold = true)
        if (!granted()) {
            col.label("Needed to draw the Assistive Touch button and floating windows above other apps.")
            col.button("Grant 'display over other apps'") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        col.label("Assistive Touch", bold = true)
        col.label("A draggable button like iPhone's AssistiveTouch: Back, NekoCore home, close app, and Exit to the main phone.")
        toggle("Enable Assistive Touch", "assistive") { on ->
            val svc = Intent().setClassName(this, "nafa.nekolabs.nekocore.ui.AssistiveService")
            if (on) { if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc) } else stopService(svc)
        }
        toggle("Hide the phone's navigation bar inside apps", "hidenav")
        col.label("Only active while Assistive Touch is enabled, so you can always navigate. Swipe from the bottom edge shows the bar briefly.")
        col.label("Floating apps", bold = true)
        toggle("Open apps in a floating window", "floating")
        col.label("Needs 'Enable freeform windows' in the phone's Developer options (a restart may be required). Without it apps open full screen as normal.")
        col.button("Open Developer options") {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (_: Throwable) { toast("Not available on this phone") }
        }
    }
}
