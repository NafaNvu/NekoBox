package nafa.nekolabs.nekocore.ui

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import nafa.nekolabs.nekocore.core.BoxCore
import nafa.nekolabs.nekocore.core.MediaIndex
import java.io.File
import java.util.concurrent.Executors

/**
 * Photo / file picker that shows NekoCore's own storage. Apps inside the sandbox that ask for
 * ACTION_GET_CONTENT / OPEN_DOCUMENT / PICK land here instead of the phone's gallery.
 */
class PickerActivity : Activity() {
    private lateinit var entries: List<MediaIndex.Entry>
    private val picked = LinkedHashSet<Long>()
    private var multiple = false
    private lateinit var root: File
    private lateinit var done: Button
    private val pool = Executors.newFixedThreadPool(3)
    private val cache = object : LruCache<Long, Bitmap>(48) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "NekoCore storage"
        root = BoxCore.get().sharedStorage()
        multiple = intent.getBooleanExtra("multiple", false)
        val mimes = (intent.getStringArrayExtra("mimes")?.toList().orEmpty() + (intent.getStringExtra("type") ?: "*/*"))
            .filter { it.isNotEmpty() }.distinct().toTypedArray()
        entries = MediaIndex.scan(root).filter { MediaIndex.matches(it.mime, mimes) }.sortedByDescending { it.mtime }

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#14162B")) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        bar.addView(TextView(this).apply { text = "NekoCore storage"; setTextColor(Color.WHITE); textSize = 18f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply { text = "Cancel"; isAllCaps = false; setOnClickListener { setResult(RESULT_CANCELED); finish() } })
        done = Button(this).apply { text = "Done"; isAllCaps = false; visibility = if (multiple) View.VISIBLE else View.GONE; setOnClickListener { finishPicked() } }
        bar.addView(done)
        col.addView(bar)

        if (entries.isEmpty()) {
            col.addView(TextView(this).apply {
                text = "NekoCore storage has no matching files.\nFiles saved by apps inside NekoCore show up here."
                setTextColor(Color.LTGRAY); textSize = 15f; gravity = Gravity.CENTER; setPadding(dp(24), dp(48), dp(24), dp(24))
            })
        } else {
            val grid = GridView(this).apply { numColumns = 3; horizontalSpacing = dp(2); verticalSpacing = dp(2); adapter = Adapter() }
            grid.setOnItemClickListener { _, v, i, _ ->
                val e = entries[i]
                if (!multiple) { picked.add(e.id); finishPicked(); return@setOnItemClickListener }
                if (!picked.remove(e.id)) picked.add(e.id)
                (v.tag as? Cell)?.mark?.visibility = if (e.id in picked) View.VISIBLE else View.GONE
                done.text = if (picked.isEmpty()) "Done" else "Done (${picked.size})"
            }
            col.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(col)
    }

    private fun finishPicked() {
        val chosen = entries.filter { it.id in picked }
        if (chosen.isEmpty()) { setResult(RESULT_CANCELED); finish(); return }
        val uris = chosen.map { Uri.parse(MediaIndex.uriFor(it)) }
        val out = Intent().setData(uris[0]).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        if (uris.size > 1) {
            val clip = ClipData.newUri(contentResolver, "files", uris[0])
            uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            out.clipData = clip
        } else out.clipData = ClipData.newUri(contentResolver, "file", uris[0])
        setResult(RESULT_OK, out)
        finish()
    }

    private class Cell(val img: ImageView, val label: TextView, val mark: TextView) { var id = -1L }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(i: Int) = entries[i]
        override fun getItemId(i: Int) = entries[i].id
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val cell: Cell
            val v: View
            if (convert == null) {
                val size = parent.width / 3
                val f = FrameLayout(this@PickerActivity).apply { layoutParams = android.widget.AbsListView.LayoutParams(size, size); setBackgroundColor(Color.parseColor("#22264A")) }
                val img = ImageView(this@PickerActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                val label = TextView(this@PickerActivity).apply { setTextColor(Color.WHITE); textSize = 11f; gravity = Gravity.CENTER; setPadding(dp(4), dp(4), dp(4), dp(4)); maxLines = 3 }
                val mark = TextView(this@PickerActivity).apply { text = "✓"; setTextColor(Color.WHITE); textSize = 22f; gravity = Gravity.CENTER; setBackgroundColor(Color.parseColor("#88B388FF")); visibility = View.GONE }
                f.addView(img, FrameLayout.LayoutParams(-1, -1)); f.addView(label, FrameLayout.LayoutParams(-1, -1)); f.addView(mark, FrameLayout.LayoutParams(-1, -1))
                cell = Cell(img, label, mark); f.tag = cell; v = f
            } else { v = convert; cell = convert.tag as Cell }
            val e = entries[i]
            cell.id = e.id
            cell.mark.visibility = if (e.id in picked) View.VISIBLE else View.GONE
            cell.img.setImageBitmap(null)
            cell.label.text = if (e.type == 1 || e.type == 3) "" else e.name
            val cached = cache.get(e.id)
            if (cached != null) cell.img.setImageBitmap(cached)
            else if (e.type == 1 || e.type == 3) pool.execute {
                val f = File(root, e.rel)
                val bmp = if (e.type == 1) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.path, o)
                    o.inSampleSize = maxOf(1, maxOf(o.outWidth, o.outHeight) / 256); o.inJustDecodeBounds = false
                    BitmapFactory.decodeFile(f.path, o)
                } else ThumbnailUtils.createVideoThumbnail(f.path, MediaStore.Images.Thumbnails.MINI_KIND)
                if (bmp != null) { cache.put(e.id, bmp); runOnUiThread { if (cell.id == e.id) cell.img.setImageBitmap(bmp) } }
            }
            return v
        }
    }
}
