package dev.nekobox.ui

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

/** Vertical scrolling page; returns the inner column to add views to. */
fun Activity.page(): LinearLayout {
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    setContentView(ScrollView(this).apply { addView(col) })
    return col
}

fun LinearLayout.label(s: String, size: Float = 15f, bold: Boolean = false): TextView =
    TextView(context).apply {
        text = s
        textSize = size
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, context.dp(6), 0, context.dp(6))
        addView(this)
    }

fun LinearLayout.button(s: String, onClick: () -> Unit): Button =
    Button(context).apply {
        text = s
        isAllCaps = false
        setOnClickListener { onClick() }
        addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

fun Activity.background(work: () -> Unit, done: (Throwable?) -> Unit) {
    thread {
        val err = try { work(); null } catch (t: Throwable) { t }
        runOnUiThread { done(err) }
    }
}

fun View.visible(v: Boolean) { visibility = if (v) View.VISIBLE else View.GONE }
