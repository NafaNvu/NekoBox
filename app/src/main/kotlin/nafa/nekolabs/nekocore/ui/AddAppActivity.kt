package nafa.nekolabs.nekocore.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import nafa.nekolabs.nekocore.core.BoxCore
import nafa.nekolabs.nekocore.core.GuestInstaller
import java.io.File
import kotlin.concurrent.thread

/** Add an app: one-tap downloads (F-Droid, microG, Aurora Store), an APK file, or an app of this phone (with search). */
class AddAppActivity : ThemedActivity() {
    private val pick = 11
    private var query = ""
    private var installed: List<ApplicationInfo> = emptyList()
    private var shown: List<ApplicationInfo> = emptyList()
    private val icons = HashMap<String, Drawable>()
    private val adapter = Rows()

    private class Quick(val name: String, val desc: String, val link: String, val run: (AddAppActivity, (String) -> Unit) -> Unit)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Add app"
        // An app inside the sandbox asked to install an APK: install it into NekoCore, not into the phone.
        intent.getStringExtra("apk_path")?.let { path ->
            setContentView(TextView(this).apply { text = "Installing into NekoCore..."; textSize = 18f; setTextColor(Theme.text(this@AddAppActivity)); setPadding(dp(24), dp(80), dp(24), dp(24)) })
            background({ val f = File(path); try { GuestInstaller.installFromFile(this, f) } finally { f.delete() } }) { err ->
                toast(if (err == null) "Installed in NekoCore" else "Install failed: ${err.message}")
                finish()
            }
            return
        }
        val pm = packageManager
        installed = pm.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != packageName }
            .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }
        shown = installed

        val txt = Theme.text(this)
        val sub = Theme.subText(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        root.setOnApplyWindowInsetsListener { v, w ->
            v.setPadding(dp(16), w.systemWindowInsetTop + dp(16), dp(16), w.systemWindowInsetBottom + dp(8))
            w
        }
        root.addView(TextView(this).apply { text = "Add app"; textSize = 24f; setTextColor(txt); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        val search = EditText(this).apply {
            hint = "Search apps on this phone"
            setHintTextColor(sub); setTextColor(txt); textSize = 15f; setSingleLine()
            background = GradientDrawable().apply { setColor(Theme.surface(this@AddAppActivity)); cornerRadius = dp(26).toFloat() }
            setPadding(dp(20), dp(11), dp(20), dp(11))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { query = s.toString().trim().lowercase(); filter() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(8) })

        val list = ListView(this).apply {
            divider = null
            setOnItemClickListener { _, _, i, _ ->
                val idx = i - headerViewsCount
                if (idx < 0 || idx >= shown.size) return@setOnItemClickListener
                val pkg = shown[idx].packageName
                toast("Importing $pkg...")
                background({ GuestInstaller.installFromInstalled(this@AddAppActivity, pkg) }) { err ->
                    if (err == null) { toast("Added"); finish() } else toast("Failed: ${err.message}")
                }
            }
        }
        list.addHeaderView(header(), null, false)
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        root.requestApplyInsets()

        thread {
            for (a in installed) {
                val d = try { pm.getApplicationIcon(a) } catch (t: Throwable) { null }
                if (d != null) synchronized(icons) { icons[a.packageName] = d }
            }
            runOnUiThread { adapter.notifyDataSetChanged() }
        }
    }

    private fun filter() {
        val pm = packageManager
        shown = if (query.isEmpty()) installed else installed.filter {
            pm.getApplicationLabel(it).toString().lowercase().contains(query) || it.packageName.lowercase().contains(query)
        }
        adapter.notifyDataSetChanged()
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { setColor(Theme.surface(this@AddAppActivity)); cornerRadius = dp(18).toFloat() }
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun header(): View {
        val txt = Theme.text(this)
        val sub = Theme.subText(this)
        val h = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        h.addView(TextView(this).apply {
            text = "Quick downloads"; textSize = 13f; setTextColor(Theme.accent(this@AddAppActivity))
            setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, dp(8), 0, dp(6))
        })
        val quick = listOf(
            Quick("F-Droid", "Open-source app store. Install apps from it straight into NekoCore.", "https://f-droid.org/F-Droid.apk") { a, say ->
                val f = File(a.cacheDir, "fdroid.apk")
                Fetch.download("https://f-droid.org/F-Droid.apk", f) { d, t -> say(pct("Downloading F-Droid", d, t)) }
                say("Installing...")
                try { GuestInstaller.installFromFile(a, f) } finally { f.delete() }
            },
            Quick("microG", "Open-source replacement for Google services: Services, Services Framework Proxy and FakeStore (from microg.org, hash checked).", "https://microg.org/fdroid/repo") { a, say ->
                for ((pkg, name, _) in MicroG.packages) {
                    if (BoxCore.get().registry().get(pkg) != null) continue
                    say("Downloading $name...")
                    MicroG.downloadAndInstall(a, pkg)
                }
            },
            Quick("Aurora Store", "Download apps from the Play Store without a Google account or Google services.", "https://f-droid.org/packages/com.aurora.store/") { a, say ->
                say("Looking up the latest version...")
                val url = Fetch.fdroidApkUrl("com.aurora.store")
                val f = File(a.cacheDir, "aurora.apk")
                Fetch.download(url, f) { d, t -> say(pct("Downloading Aurora Store", d, t)) }
                say("Installing...")
                try { GuestInstaller.installFromFile(a, f) } finally { f.delete() }
            },
        )
        for (q in quick) {
            val c = card()
            c.addView(TextView(this).apply { text = q.name; textSize = 17f; setTextColor(txt); setTypeface(typeface, android.graphics.Typeface.BOLD) })
            c.addView(TextView(this).apply { text = q.desc; textSize = 13f; setTextColor(sub); setPadding(0, dp(2), 0, dp(4)) })
            c.addView(TextView(this).apply { text = q.link; textSize = 12f; setTextColor(Theme.accent(this@AddAppActivity)); setTextIsSelectable(true) })
            val status = TextView(this).apply { textSize = 12f; setTextColor(sub); visibility = View.GONE; setPadding(0, dp(6), 0, 0) }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            val go = chip("Download and install", true)
            val copy = chip("Copy link", false)
            row.addView(go, LinearLayout.LayoutParams(0, -2, 2f).apply { rightMargin = dp(8) })
            row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            copy.setOnClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", q.link))
                toast("Link copied")
            }
            go.setOnClickListener {
                if (!go.isEnabled) return@setOnClickListener
                go.isEnabled = false; go.alpha = 0.5f
                status.visibility = View.VISIBLE
                status.text = "Starting..."
                thread {
                    val err = try { q.run(this) { s -> runOnUiThread { status.text = s } }; null } catch (t: Throwable) { t }
                    runOnUiThread {
                        go.isEnabled = true; go.alpha = 1f
                        status.text = if (err == null) "Installed in NekoCore. Find it on the home screen." else "Failed: ${err.message}"
                        if (err == null) toast("${q.name} installed")
                    }
                }
            }
            c.addView(row)
            c.addView(status)
            h.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        h.button("Pick an APK file...") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), pick)
        }
        h.addView(TextView(this).apply {
            text = "From this phone (tap to copy into NekoCore)"; textSize = 13f; setTextColor(Theme.accent(this@AddAppActivity))
            setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, dp(18), 0, dp(6))
        })
        return h
    }

    private fun pct(label: String, d: Long, t: Long) = if (t > 0) "$label... ${(d * 100 / t).toInt()}%" else "$label... ${d / 1024} KB"

    private fun chip(label: String, primary: Boolean) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER
        val a = Theme.accent(this@AddAppActivity)
        setTextColor(if (primary) Theme.onColor(a) else Theme.text(this@AddAppActivity))
        background = GradientDrawable().apply { setColor(if (primary) a else 0x22808080); cornerRadius = dp(14).toFloat() }
        setPadding(dp(12), dp(11), dp(12), dp(11))
    }

    private inner class Rows : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ai = shown[position]
            val row = LinearLayout(this@AddAppActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            row.addView(ImageView(this@AddAppActivity).apply {
                val d = synchronized(icons) { icons[ai.packageName] }
                if (d != null) setImageDrawable(d) else setImageDrawable(GradientDrawable().apply { setColor(Theme.surface(this@AddAppActivity)); cornerRadius = dp(10).toFloat() })
                shapeIcon(this, dp(42))
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            val names = LinearLayout(this@AddAppActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
            names.addView(TextView(this@AddAppActivity).apply { text = packageManager.getApplicationLabel(ai); textSize = 15f; setTextColor(Theme.text(this@AddAppActivity)); setSingleLine() })
            names.addView(TextView(this@AddAppActivity).apply { text = ai.packageName; textSize = 11f; setTextColor(Theme.subText(this@AddAppActivity)); setSingleLine() })
            row.addView(names)
            return row
        }
    }

    @Deprecated("fine for a small host app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != pick || resultCode != RESULT_OK) return
        background({
            val tmp = File(cacheDir, "import.apk")
            try {
                contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                GuestInstaller.installFromFile(this, tmp)
            } finally { tmp.delete() }
        }) { err -> if (err == null) { toast("Added"); finish() } else toast("Failed: ${err.message}") }
    }
}
