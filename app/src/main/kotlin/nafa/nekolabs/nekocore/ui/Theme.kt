package nafa.nekolabs.nekocore.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import java.io.File

/** User-customisable look of NekoCore's own screens (not of the apps inside it). */
object Theme {
    const val MODE_DARK = 0
    const val MODE_AMOLED = 1
    const val MODE_LIGHT = 2
    const val MODE_SYSTEM = 3

    const val SHAPE_CIRCLE = 0
    const val SHAPE_SQUIRCLE = 1
    const val SHAPE_SQUARE = 2
    const val SHAPE_ORIGINAL = 3

    const val WALL_CUSTOM = -1

    val accents = intArrayOf(0xFF8FB4FF.toInt(), 0xFFFF8FB1.toInt(), 0xFF7EE0A5.toInt(), 0xFFFFC857.toInt(),
        0xFFB69CFF.toInt(), 0xFF5FD3E6.toInt(), 0xFFFF7A6B.toInt(), 0xFFE0E0E0.toInt())

    class Wall(val name: String, val a: Int, val b: Int, val c: Int)
    val walls = listOf(
        Wall("Aurora", 0xFF141E30.toInt(), 0xFF243B55.toInt(), 0xFF2B2F5B.toInt()),
        Wall("Sunset", 0xFF2D1B3A.toInt(), 0xFF5C2A5E.toInt(), 0xFF9C3F5E.toInt()),
        Wall("Forest", 0xFF0F2A24.toInt(), 0xFF1E4D3E.toInt(), 0xFF2F6B4F.toInt()),
        Wall("Ocean", 0xFF0B1F33.toInt(), 0xFF0F4C75.toInt(), 0xFF1B6CA8.toInt()),
        Wall("Graphite", 0xFF16181D.toInt(), 0xFF23262E.toInt(), 0xFF2F333D.toInt()),
        Wall("Sakura", 0xFF3A1F33.toInt(), 0xFF7A3E63.toInt(), 0xFFC66B8F.toInt()),
    )

    private fun p(c: Context) = c.applicationContext.getSharedPreferences("nekocore_ui", Context.MODE_PRIVATE)
    private fun getInt(c: Context, k: String, d: Int) = p(c).getInt(k, d)
    private fun putInt(c: Context, k: String, v: Int) { p(c).edit().putInt(k, v).putInt("version", p(c).getInt("version", 0) + 1).apply() }
    private fun putBool(c: Context, k: String, v: Boolean) { p(c).edit().putBoolean(k, v).putInt("version", p(c).getInt("version", 0) + 1).apply() }

    /** Bumped on every change, so screens know when to rebuild. */
    fun version(c: Context) = getInt(c, "version", 0)

    fun accent(c: Context) = getInt(c, "accent", accents[0])
    fun setAccent(c: Context, v: Int) = putInt(c, "accent", v)
    fun mode(c: Context) = getInt(c, "mode", MODE_DARK)
    fun setMode(c: Context, v: Int) = putInt(c, "mode", v)
    fun columns(c: Context) = getInt(c, "columns", 4).coerceIn(3, 6)
    fun setColumns(c: Context, v: Int) = putInt(c, "columns", v)
    fun shape(c: Context) = getInt(c, "shape", SHAPE_SQUIRCLE)
    fun setShape(c: Context, v: Int) = putInt(c, "shape", v)
    fun iconDp(c: Context) = getInt(c, "iconDp", 56)
    fun setIconDp(c: Context, v: Int) = putInt(c, "iconDp", v)
    fun labels(c: Context) = p(c).getBoolean("labels", true)
    fun setLabels(c: Context, v: Boolean) = putBool(c, "labels", v)
    fun clock(c: Context) = p(c).getBoolean("clock", true)
    fun setClock(c: Context, v: Boolean) = putBool(c, "clock", v)
    fun wall(c: Context) = getInt(c, "wall", 0)
    fun setWall(c: Context, v: Int) = putInt(c, "wall", v)

    fun wallpaperFile(c: Context) = File(c.filesDir, "wallpaper.jpg")

    fun isLight(c: Context): Boolean = when (mode(c)) {
        MODE_LIGHT -> true
        MODE_SYSTEM -> (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
        else -> false
    }

    fun text(c: Context) = if (isLight(c)) 0xFF161A2B.toInt() else Color.WHITE
    fun subText(c: Context) = if (isLight(c)) 0xFF4A5068.toInt() else 0xB3FFFFFF.toInt()
    fun surface(c: Context) = if (isLight(c)) 0x1A000000 else 0x33FFFFFF
    fun sheet(c: Context) = when {
        isLight(c) -> 0xFFF4F6FB.toInt()
        mode(c) == MODE_AMOLED -> 0xFF121212.toInt()
        else -> 0xFF1B2540.toInt()
    }

    /** Black or white, whichever reads better on [bg]. */
    fun onColor(bg: Int): Int {
        val l = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255.0
        return if (l > 0.6) 0xFF111111.toInt() else Color.WHITE
    }

    private fun blend(c: Int, with: Int, t: Float): Int {
        val r = Color.red(c) + ((Color.red(with) - Color.red(c)) * t).toInt()
        val g = Color.green(c) + ((Color.green(with) - Color.green(c)) * t).toInt()
        val b = Color.blue(c) + ((Color.blue(with) - Color.blue(c)) * t).toInt()
        return Color.rgb(r, g, b)
    }

    /** A fresh drawable for the window background. */
    fun background(c: Context): Drawable {
        val light = isLight(c)
        val w = wall(c)
        if (w == WALL_CUSTOM) {
            val f = wallpaperFile(c)
            if (f.exists()) {
                val bmp: Bitmap? = BitmapFactory.decodeFile(f.path)
                if (bmp != null) {
                    return LayerDrawable(arrayOf(BitmapDrawable(c.resources, bmp), ColorDrawable(if (light) 0x55FFFFFF else 0x66000000)))
                }
            }
        }
        if (mode(c) == MODE_AMOLED) return ColorDrawable(Color.BLACK)
        val wl = walls[w.coerceIn(0, walls.size - 1)]
        val cols = intArrayOf(wl.a, wl.b, wl.c).map { if (light) blend(it, Color.WHITE, 0.82f) else it }.toIntArray()
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, cols)
    }

    /** Pick, centre-crop to the screen shape and store a wallpaper image. */
    fun saveWallpaper(c: Context, src: File) {
        val dm = c.resources.displayMetrics
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= dm.widthPixels && o.outHeight / (sample * 2) >= dm.heightPixels) sample *= 2
        val full = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: error("Not an image")
        val tw = dm.widthPixels
        val th = dm.heightPixels
        val scale = maxOf(tw.toFloat() / full.width, th.toFloat() / full.height)
        val sw = (tw / scale).toInt().coerceAtMost(full.width)
        val sh = (th / scale).toInt().coerceAtMost(full.height)
        val x = (full.width - sw) / 2
        val y = (full.height - sh) / 2
        val out = Bitmap.createScaledBitmap(Bitmap.createBitmap(full, x, y, sw, sh), tw, th, true)
        wallpaperFile(c).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        setWall(c, WALL_CUSTOM)
    }
}
