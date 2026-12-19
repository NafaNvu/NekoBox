package nafa.nekolabs.nekocore.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import nafa.nekolabs.nekocore.R
import nafa.nekolabs.nekocore.core.BoxCore
import nafa.nekolabs.nekocore.core.GuestApp
import nafa.nekolabs.nekocore.core.GuestInstaller
import kotlin.concurrent.thread

/** Home-screen style grid of sandboxed apps. Colours, wallpaper, grid and icon shape come from [Theme]. */
class MainActivity : ThemedActivity() {
    private var all: List<GuestApp> = emptyList()
    private var shown: List<GuestApp> = emptyList()
    private val icons = HashMap<String, Drawable>()
    private lateinit var grid: GridView
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val txt = Theme.text(this)
        val sub = Theme.subText(this)
        val surface = Theme.surface(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        root.setOnApplyWindowInsetsListener { v, w ->
            v.setPadding(dp(16), w.systemWindowInsetTop + dp(24), dp(16), w.systemWindowInsetBottom + dp(10))
            w
        }

        if (Theme.clock(this)) {
            root.addView(TextClock(this).apply {
                format12Hour = "h:mm"; format24Hour = "HH:mm"
                textSize = 56f; setTextColor(txt); typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            })
            root.addView(TextClock(this).apply {
                format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"
                textSize = 15f; setTextColor(sub)
            })
        }

        search = EditText(this).apply {
            hint = "Search apps"
            setHintTextColor(sub); setTextColor(txt)
            textSize = 15f; setSingleLine()
            background = pill(surface, 28)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = applyFilter()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18); bottomMargin = dp(12) })

        grid = GridView(this).apply {
            numColumns = Theme.columns(this@MainActivity)
            verticalSpacing = dp(18)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, i, _ -> launch(shown[i]) }
            setOnItemLongClickListener { _, _, i, _ -> menu(shown[i]); true }
        }
        empty = TextView(this).apply {
            text = "No apps yet.\nTap  Add app  below, or download F-Droid / microG there."
            setTextColor(sub); textSize = 16f; gravity = Gravity.CENTER
        }
        val body = android.widget.FrameLayout(this)
        body.addView(grid)
        body.addView(empty, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = pill(surface, 32)
            setPadding(dp(6), dp(10), dp(6), dp(10))
        }
        fun dockItem(icon: Int, label: String, cls: Class<*>) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(4))
                setOnClickListener { startActivity(Intent(this@MainActivity, cls)) }
            }
            item.addView(ImageView(this).apply { setImageResource(icon); setColorFilter(Theme.accent(this@MainActivity)) }, LinearLayout.LayoutParams(dp(26), dp(26)))
            item.addView(TextView(this).apply {
                text = label; gravity = Gravity.CENTER; textSize = 11f; setTextColor(txt); setPadding(0, dp(3), 0, 0)
                setSingleLine()
            })
            dock.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
        }
        dockItem(R.drawable.ic_add, "Add app", AddAppActivity::class.java)
        dockItem(R.drawable.ic_shield, "microG", GmsManagerActivity::class.java)
        dockItem(R.drawable.ic_puzzle, "Xposed", XposedActivity::class.java)
        dockItem(R.drawable.ic_pin, "Floating", FloatingActivity::class.java)
        dockItem(R.drawable.ic_palette, "Look", AppearanceActivity::class.java)
        dockItem(R.drawable.ic_doc, "Log", LogActivity::class.java)
        root.addView(dock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        setContentView(root)
        root.requestApplyInsets()
    }

    override fun onResume() {
        super.onResume()
        all = BoxCore.get().registry().apps().sortedBy { it.label().lowercase() }
        applyFilter()
        thread { // load icons off the UI thread
            for (a in all) if (!synchronized(icons) { icons.containsKey(a.pkg) }) loadIcon(a)?.let { synchronized(icons) { icons[a.pkg] = it } }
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
        val reg = BoxCore.get().registry()
        sheet(
            app.label(), app.pkg, synchronized(icons) { icons[app.pkg] },
            listOf(
                SheetItem(R.drawable.ic_play, "Open") { launch(app) },
                SheetItem(R.drawable.ic_folder, "Storage access") {
                    startActivity(Intent(this, StorageSettingsActivity::class.java).putExtra("pkg", app.pkg))
                },
                SheetItem(R.drawable.ic_pin, "Fake location") {
                    startActivity(Intent(this, FakeLocationActivity::class.java).putExtra("pkg", app.pkg))
                },
                SheetItem(R.drawable.ic_puzzle, if (app.xposed()) "Xposed: ON (tap to turn off)" else "Xposed: OFF (tap to turn on)") {
                    reg.update(app.pkg, "xposed", !app.xposed()); toast("Takes effect on next launch"); onResume()
                },
                SheetItem(R.drawable.ic_stop, "Force stop") { BoxCore.get().stop(app.pkg) },
                SheetItem(R.drawable.ic_trash, "Remove (deletes its data)", danger = true) {
                    AlertDialog.Builder(this).setMessage("Delete ${app.label()} and ALL its sandbox data?")
                        .setPositiveButton("Delete") { _, _ -> GuestInstaller.uninstall(app.pkg); onResume() }
                        .setNegativeButton("Cancel", null).show()
                },
            ),
        )
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val app = shown[position]
            val ctx = this@MainActivity
            val size = dp(Theme.iconDp(ctx))
            val cell = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val icon = ImageView(ctx).apply {
                val d = synchronized(icons) { icons[app.pkg] }
                setImageDrawable(d ?: pill(Theme.surface(ctx), 14))
                shapeIcon(this, size)
            }
            cell.addView(icon, LinearLayout.LayoutParams(size, size))
            if (Theme.labels(ctx)) {
                cell.addView(TextView(ctx).apply {
                    text = app.label(); textSize = 12f; setTextColor(Theme.text(ctx)); gravity = Gravity.CENTER
                    setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(2), dp(6), dp(2), 0)
                }, LinearLayout.LayoutParams(-1, -2))
            }
            return cell
        }
    }
}

/** Clips [v] to the icon shape the user picked (circle, squircle, square or the app's own). */
fun shapeIcon(v: View, sizePx: Int) {
    val ctx = v.context
    val radius = when (Theme.shape(ctx)) {
        Theme.SHAPE_CIRCLE -> sizePx / 2f
        Theme.SHAPE_SQUIRCLE -> sizePx * 0.30f
        Theme.SHAPE_SQUARE -> sizePx * 0.12f
        else -> -1f
    }
    if (radius < 0) { v.clipToOutline = false; return }
    v.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, radius) }
    }
    v.clipToOutline = true
}
