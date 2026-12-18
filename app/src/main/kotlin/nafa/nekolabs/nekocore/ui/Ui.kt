package nafa.nekolabs.nekocore.ui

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

/** Base for every NekoCore screen: applies the user's theme (light/dark, wallpaper) before anything is drawn. */
open class ThemedActivity : Activity() {
    private var themeVersion = -1

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        setTheme(if (Theme.isLight(this)) android.R.style.Theme_Material_Light_NoActionBar else android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.setBackgroundDrawable(Theme.background(this))
        var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        if (Theme.isLight(this)) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (android.os.Build.VERSION.SDK_INT >= 26) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
        themeVersion = Theme.version(this)
    }

    override fun onResume() {
        super.onResume()
        if (themeVersion != Theme.version(this)) recreate()
    }

    /** Space for the status bar on top and the gesture bar at the bottom. */
    protected fun insets(v: View) {
        v.setOnApplyWindowInsetsListener { view, w ->
            view.setPadding(view.paddingLeft, w.systemWindowInsetTop + dp(8), view.paddingRight, w.systemWindowInsetBottom + dp(8))
            w
        }
    }
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

/** Vertical scrolling page; returns the inner column to add views to. */
fun Activity.page(): LinearLayout {
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    val sv = ScrollView(this).apply { addView(col); clipToPadding = false }
    setContentView(sv)
    sv.setOnApplyWindowInsetsListener { v, w ->
        v.setPadding(0, w.systemWindowInsetTop, 0, w.systemWindowInsetBottom)
        w
    }
    sv.requestApplyInsets()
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
        val a = Theme.accent(context)
        background = android.graphics.drawable.GradientDrawable().apply { setColor(a); cornerRadius = context.dp(14).toFloat() }
        setTextColor(Theme.onColor(a))
        stateListAnimator = null
        setOnClickListener { onClick() }
        addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(6) })
    }

fun Activity.background(work: () -> Unit, done: (Throwable?) -> Unit) {
    thread {
        val err = try { work(); null } catch (t: Throwable) { t }
        runOnUiThread { done(err) }
    }
}

fun View.visible(v: Boolean) { visibility = if (v) View.VISIBLE else View.GONE }
