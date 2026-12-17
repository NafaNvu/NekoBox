package dev.nekobox.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import dev.nekobox.core.Diag

/** Shows the in-app log (hook errors and crashes of sandboxed apps). Copy it when reporting a bug. */
class LogActivity : Activity() {
    private lateinit var text: TextView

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
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("NekoBox log", text.text))
            toast("Copied")
        }
        add("Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.text.toString()), "Share log"))
        }
        add("Clear") { Diag.clear(); load() }
        col.addView(bar)
        text = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        col.addView(text)
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() {
        val s = "NekoBox build ${dev.nekobox.BuildConfig.BUILD_ID}\n" + Diag.read()
        text.text = if (s.isEmpty()) "(log is empty)" else s
    }
}
