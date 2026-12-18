package nafa.nekolabs.nekocore.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.io.File

/** Customise NekoCore's own look: mode, accent colour, wallpaper, icon shape and size, grid, labels. */
class AppearanceActivity : ThemedActivity() {
    private val pickWall = 41

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Look"
        val col = page()
        val ctx = this

        col.label("Look", 24f, true)
        preview(col)

        section(col, "Mode")
        chips(col, listOf("Dark", "AMOLED", "Light", "System"), Theme.mode(ctx)) { Theme.setMode(ctx, it); recreate() }

        section(col, "Accent colour")
        val sw = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(4)) }
        for (c in Theme.accents) {
            val chosen = Theme.accent(ctx) == c
            row.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(c)
                    if (chosen) setStroke(dp(3), Theme.text(ctx))
                }
                setOnClickListener { Theme.setAccent(ctx, c); recreate() }
            }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
        }
        sw.addView(row)
        col.addView(sw)
        val hexRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val hex = EditText(ctx).apply {
            hint = "Custom colour, e.g. FF8800"; setSingleLine(); textSize = 14f
            setTextColor(Theme.text(ctx)); setHintTextColor(Theme.subText(ctx))
            filters = arrayOf(android.text.InputFilter.LengthFilter(7))
        }
        hexRow.addView(hex, LinearLayout.LayoutParams(0, -2, 1f))
        hexRow.addView(small("Apply") {
            try {
                val c = Color.parseColor("#" + hex.text.toString().trim().removePrefix("#"))
                Theme.setAccent(ctx, c or 0xFF000000.toInt()); recreate()
            } catch (t: Throwable) { toast("Not a valid colour. Use 6 hex digits, like FF8800.") }
        })
        col.addView(hexRow)

        section(col, "Wallpaper")
        val wsv = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val wrow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(4)) }
        Theme.walls.forEachIndexed { i, w ->
            val chosen = Theme.wall(ctx) == i
            val tile = TextView(ctx).apply {
                text = w.name; textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(w.a, w.b, w.c)).apply {
                    cornerRadius = dp(14).toFloat()
                    if (chosen) setStroke(dp(3), Theme.accent(ctx))
                }
                setOnClickListener { Theme.setWall(ctx, i); recreate() }
            }
            wrow.addView(tile, LinearLayout.LayoutParams(dp(84), dp(64)).apply { rightMargin = dp(10) })
        }
        wsv.addView(wrow)
        col.addView(wsv)
        col.button(if (Theme.wall(ctx) == Theme.WALL_CUSTOM) "Change my image..." else "Use my own image...") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), pickWall)
        }

        section(col, "Icon shape")
        chips(col, listOf("Circle", "Squircle", "Square", "Original"), Theme.shape(ctx)) { Theme.setShape(ctx, it); recreate() }

        section(col, "Icon size")
        val sizes = listOf(48, 56, 68)
        chips(col, listOf("Small", "Medium", "Large"), sizes.indexOf(Theme.iconDp(ctx)).coerceAtLeast(1)) { Theme.setIconDp(ctx, sizes[it]); recreate() }

        section(col, "Columns")
        chips(col, listOf("3", "4", "5", "6"), Theme.columns(ctx) - 3) { Theme.setColumns(ctx, it + 3); recreate() }

        section(col, "Home screen")
        toggle(col, "Show app names", Theme.labels(ctx)) { Theme.setLabels(ctx, it) }
        toggle(col, "Show clock", Theme.clock(ctx)) { Theme.setClock(ctx, it) }

        col.button("Reset to default") {
            getSharedPreferences("nekocore_ui", MODE_PRIVATE).edit().clear().putInt("version", Theme.version(ctx) + 1).apply()
            Theme.wallpaperFile(ctx).delete()
            recreate()
        }
    }

    private fun section(col: LinearLayout, s: String) {
        col.addView(TextView(this).apply {
            text = s; textSize = 13f; setTextColor(Theme.accent(this@AppearanceActivity))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(20), 0, dp(6))
        })
    }

    private fun small(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER
        val a = Theme.accent(this@AppearanceActivity)
        setTextColor(Theme.onColor(a))
        background = GradientDrawable().apply { setColor(a); cornerRadius = dp(18).toFloat() }
        setPadding(dp(18), dp(9), dp(18), dp(9))
        setOnClickListener { onClick() }
    }

    private fun chips(col: LinearLayout, names: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val sv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val a = Theme.accent(this)
        names.forEachIndexed { i, n ->
            val on = i == selected
            row.addView(TextView(this).apply {
                text = n; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(if (on) Theme.onColor(a) else Theme.text(this@AppearanceActivity))
                background = GradientDrawable().apply { setColor(if (on) a else Theme.surface(this@AppearanceActivity)); cornerRadius = dp(18).toFloat() }
                setPadding(dp(18), dp(9), dp(18), dp(9))
                setOnClickListener { onPick(i) }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        }
        sv.addView(row)
        col.addView(sv)
    }

    private fun toggle(col: LinearLayout, label: String, on: Boolean, onChange: (Boolean) -> Unit) {
        col.addView(Switch(this).apply {
            text = label; isChecked = on; textSize = 15f; setTextColor(Theme.text(this@AppearanceActivity))
            setPadding(0, dp(8), 0, dp(8))
            setOnCheckedChangeListener { _, v -> onChange(v); recreate() }
        })
    }

    /** A miniature home screen with the chosen wallpaper, accent and icon shape. */
    private fun preview(col: LinearLayout) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.background(this@AppearanceActivity)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(22).toFloat()) }
            }
        }
        card.addView(TextView(this).apply { text = "12:30"; textSize = 34f; setTextColor(Theme.text(this@AppearanceActivity)) })
        val icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        val names = listOf("Files", "Chat", "Maps", "Music")
        val size = dp(Theme.iconDp(this))
        for (n in names) {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val tile = TextView(this).apply {
                text = n.take(1); textSize = 20f; gravity = Gravity.CENTER
                val a = Theme.accent(this@AppearanceActivity)
                setTextColor(Theme.onColor(a))
                background = GradientDrawable().apply { setColor(a) }
                shapeIcon(this, size)
            }
            cell.addView(tile, LinearLayout.LayoutParams(size, size))
            if (Theme.labels(this)) cell.addView(TextView(this).apply {
                text = n; textSize = 11f; setTextColor(Theme.text(this@AppearanceActivity)); setPadding(0, dp(4), 0, 0)
            })
            icons.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        card.addView(icons)
        col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    @Deprecated("fine for a small host app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != pickWall || resultCode != RESULT_OK) return
        background({
            val tmp = File(cacheDir, "wall_src")
            contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            try { Theme.saveWallpaper(this, tmp) } finally { tmp.delete() }
        }) { err -> if (err == null) recreate() else toast("Could not use that image: ${err.message}") }
    }
}
