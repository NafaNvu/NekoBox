package dev.nekobox.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import dev.nekobox.core.BoxCore
import dev.nekobox.core.GuestInstaller
import java.io.File

class AddAppActivity : Activity() {
    private val pick = 11

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Add app to sandbox"
        // An app inside the sandbox asked to install an APK: install it into NekoBox, not into the phone.
        intent.getStringExtra("apk_path")?.let { path ->
            setContentView(android.widget.TextView(this).apply { text = "Installing into NekoBox..."; textSize = 18f; setPadding(dp(24), dp(24), dp(24), dp(24)) })
            background({ val f = File(path); try { GuestInstaller.installFromFile(this, f) } finally { f.delete() } }) { err ->
                toast(if (err == null) "Installed in NekoBox" else "Install failed: ${err.message}")
                finish()
            }
            return
        }
        val pm = packageManager
        val installed = pm.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != packageName }
            .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.button("Pick an APK file...") {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), pick,
            )
        }
        val list = ListView(this)
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, installed.map { "${pm.getApplicationLabel(it)}\n${it.packageName}" })
        list.setOnItemClickListener { _, _, i, _ ->
            val pkg = installed[i].packageName
            toast("Importing $pkg...")
            background({ GuestInstaller.installFromInstalled(this, pkg) }) { err ->
                if (err == null) { toast("Added"); finish() } else toast("Failed: ${err.message}")
            }
        }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    @Deprecated("fine for a small host app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != pick || resultCode != RESULT_OK) return
        background({
            val tmp = File(cacheDir, "import.apk")
            contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            GuestInstaller.installFromFile(this, tmp)
            tmp.delete()
        }) { err -> if (err == null) { toast("Added"); finish() } else toast("Failed: ${err.message}") }
    }
}
