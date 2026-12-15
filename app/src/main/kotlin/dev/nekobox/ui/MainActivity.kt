package dev.nekobox.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import dev.nekobox.core.BoxCore
import dev.nekobox.core.GuestApp
import dev.nekobox.core.GuestInstaller
import kotlin.concurrent.thread

/** Home-screen style grid of sandboxed apps. */
class MainActivity : Activity() {
    private var all: List<GuestApp> = emptyList()
    private var shown: List<GuestApp> = emptyList()
    private val icons = HashMap<String, Drawable>()
    private lateinit var grid: GridView
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF141E30.toInt(), 0xFF243B55.toInt(), 0xFF2B2F5B.toInt()))
            setPadding(dp(16), dp(44), dp(16), dp(12))
        }

        root.addView(TextClock(this).apply {
            format12Hour = "h:mm"; format24Hour = "HH:mm"
            textSize = 56f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        root.addView(TextClock(this).apply {
            format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"
            textSize = 15f; setTextColor(0xCCFFFFFF.toInt())
        })

        search = EditText(this).apply {
            hint = "Search apps"
            setHintTextColor(0x88FFFFFF.toInt()); setTextColor(Color.WHITE)
            textSize = 15f; setSingleLine()
            background = pill(0x33FFFFFF, 28)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20); bottomMargin = dp(12) })

        grid = GridView(this).apply {
            numColumns = 4
            verticalSpacing = dp(18)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, i, _ -> launch(shown[i]) }
            setOnItemLongClickListener { _, _, i, _ -> menu(shown[i]); true }
        }
        empty = TextView(this).apply {
            text = "No apps yet.\nTap  +  below to add one."
            setTextColor(0xCCFFFFFF.toInt()); textSize = 16f; gravity = Gravity.CENTER
        }
        val body = android.widget.FrameLayout(this)
        body.addView(grid)
        body.addView(empty, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = pill(0x33FFFFFF, 32)
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        fun dockItem(glyph: String, label: String, cls: Class<*>) {
            dock.addView(TextView(this).apply {
                text = "$glyph\n$label"; gravity = Gravity.CENTER; textSize = 12f; setTextColor(Color.WHITE)
                setOnClickListener { startActivity(Intent(this@MainActivity, cls)) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        dockItem("＋", "Add app", AddAppActivity::class.java)
        dockItem("G", "microG", GmsManagerActivity::class.java)
        dockItem("X", "Xposed", XposedActivity::class.java)
        root.addView(dock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        all = BoxCore.get().registry().apps().sortedBy { it.label().lowercase() }
        applyFilter()
        thread { // load icons off the UI thread
            for (a in all) if (!icons.containsKey(a.pkg)) loadIcon(a)?.let { synchronized(icons) { icons[a.pkg] = it } }
            runOnUiThread { adapter.notifyDataSetChanged() }
        }
    }

    private fun applyFilter() {
        val q = search.text.toString().trim().lowercase()
        shown = if (q.isEmpty()) all else all.filter { it.label().lowercase().contains(q) || it.pkg.contains(q) }
        empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun loadIcon(app: GuestApp): Drawable? = try {
        val pi = packageManager.getPackageArchiveInfo(app.apk(), 0)
        val ai = pi?.applicationInfo
        if (ai == null) null else { ai.sourceDir = app.apk(); ai.publicSourceDir = app.apk(); ai.loadIcon(packageManager) }
    } catch (t: Throwable) { null }

    private fun pill(color: Int, radiusDp: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radiusDp).toFloat() }

    private fun launch(app: GuestApp) {
        background({ BoxCore.get().launch(app.pkg) }) { err -> err?.let { toast("Launch failed: ${it.message}") } }
    }

    private fun menu(app: GuestApp) {
        val xp = if (app.xposed()) "Xposed: ON (tap to turn off)" else "Xposed: OFF (tap to turn on)"
        val items = arrayOf("Open", "Storage access", "Fake location", xp, "Force stop", "Remove (deletes its data)")
        AlertDialog.Builder(this).setTitle(app.label()).setItems(items) { _, w ->
            when (w) {
                0 -> launch(app)
                1 -> startActivity(Intent(this, StorageSettingsActivity::class.java).putExtra("pkg", app.pkg))
                2 -> startActivity(Intent(this, FakeLocationActivity::class.java).putExtra("pkg", app.pkg))
                3 -> { BoxCore.get().registry().update(app.pkg, "xposed", !app.xposed()); toast("Takes effect on next launch"); onResume() }
                4 -> BoxCore.get().stop(app.pkg)
                5 -> AlertDialog.Builder(this).setMessage("Delete ${app.label()} and ALL its sandbox data?")
                    .setPositiveButton("Delete") { _, _ -> GuestInstaller.uninstall(app.pkg); onResume() }
                    .setNegativeButton("Cancel", null).show()
            }
        }.show()
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val app = shown[position]
            val cell = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val icon = ImageView(this@MainActivity).apply {
                val d = synchronized(icons) { icons[app.pkg] }
                setImageDrawable(d ?: pill(0x44FFFFFF, 14))
            }
            cell.addView(icon, LinearLayout.LayoutParams(dp(56), dp(56)))
            cell.addView(TextView(this@MainActivity).apply {
                text = app.label(); textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(2), dp(6), dp(2), 0)
            }, LinearLayout.LayoutParams(-1, -2))
            return cell
        }
    }
}
