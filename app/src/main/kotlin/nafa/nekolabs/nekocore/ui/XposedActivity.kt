package nafa.nekolabs.nekocore.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.LinearLayout
import nafa.nekolabs.nekocore.core.BoxCore
import java.io.File

/** Registers Xposed-API module APKs. Turn Xposed on per app from the main list (long-press). */
class XposedActivity : ThemedActivity() {
    private val pick = 21
    private lateinit var col: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Xposed modules"
        col = page()
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        col.removeAllViews()
        col.label("Modules only run inside sandboxed apps that have Xposed turned ON, never system-wide.")
        col.button("Add module APK...") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), pick)
        }
        val reg = BoxCore.get().registry()
        for ((pkg, apk, enabled) in reg.modules().map { Triple(it[0], it[1], it[2].toBoolean()) }) {
            col.button("${if (enabled) "[ON] " else "[OFF] "}$pkg") {
                AlertDialog.Builder(this).setTitle(pkg).setItems(arrayOf(if (enabled) "Disable" else "Enable", "Remove")) { _, w ->
                    if (w == 0) reg.putModule(pkg, apk, !enabled) else { reg.removeModule(pkg); File(apk).delete() }
                    render()
                }.show()
            }
        }
    }

    @Deprecated("fine for a small host app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != pick || resultCode != RESULT_OK) return
        background({
            val dir = File(filesDir, "xposed").apply { mkdirs() }
            val tmp = File(dir, "incoming.apk")
            contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            val pi = packageManager.getPackageArchiveInfo(tmp.path, PackageManager.GET_META_DATA) ?: error("Not an APK")
            if (pi.applicationInfo?.metaData?.containsKey("xposedmodule") != true) { tmp.delete(); error("Not an Xposed module (no xposedmodule meta-data)") }
            val dest = File(dir, "${pi.packageName}.apk")
            dest.delete(); tmp.renameTo(dest); dest.setReadOnly()
            BoxCore.get().registry().putModule(pi.packageName, dest.path, true)
        }) { err -> if (err != null) toast(err.message ?: "Failed"); render() }
    }
}
