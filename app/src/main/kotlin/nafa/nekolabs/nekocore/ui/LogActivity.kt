package nafa.nekolabs.nekocore.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import nafa.nekolabs.nekocore.core.Diag

/** Shows the in-app log (hook errors and crashes of sandboxed apps). Copy it when reporting a bug. */
class LogActivity : ThemedActivity() {
    private lateinit var text: TextView
    /** null = NekoCore's own log; otherwise a logcat filter spec (system log of all NekoCore processes, incl. sandboxed apps). */
    private var mode: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Log"
        val col = page()
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(label: String, onClick: () -> Unit) {
            bar.addView(android.widget.Button(this).apply { this.text = label; isAllCaps = false; setOnClickListener { onClick() } },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        add("Refresh") { load() }
        add("Copy") {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("NekoCore log", text.text))
            toast("Copied")
        }
        add("Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.text.toString()), "Share log"))
        }
        add("Clear") { Diag.clear(); mode = null; load() }
        add("Logcat") { mode = "*:W"; load() }
        add("Logcat+") { mode = "*:I"; load() }
        col.addView(bar)
        text = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        col.addView(text)
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() {
        val head = "NekoCore build ${nafa.nekolabs.nekocore.BuildConfig.BUILD_ID}\n"
        val m = mode
        if (m == null) {
            val s = head + Diag.read()
            text.text = if (s.isEmpty()) "(log is empty)" else s
            return
        }
        text.text = head + "(reading logcat...)"
        Thread {
            val out = try {
                val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "4000", m))
                val lines = p.inputStream.bufferedReader().readLines()
                    .filter { !it.contains("Unsafe;") && !it.contains("hiddenapi", true) && !it.contains("PackageParser") && !it.contains("LastMsysLogins") && !it.contains("/chatty") }
                lines.takeLast(1500).joinToString("\n")
            } catch (t: Throwable) { "logcat failed: $t" }
            runOnUiThread { if (mode == m) text.text = head + "[NekoCore log]\n" + Diag.read().takeLast(12000) + "\n[logcat $m]\n" + out }
        }.start()
    }
}
