package nafa.nekolabs.nekocore.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import nafa.nekolabs.nekocore.core.BoxCore
import nafa.nekolabs.nekocore.core.GoogleSigs
import nafa.nekolabs.nekocore.core.GuestInstaller
import java.io.File

/** microG manager: install microG into the sandbox in place of Google Play services. */
class GmsManagerActivity : ThemedActivity() {
    private lateinit var col: LinearLayout
    private val pick = 31
    private var pickPkg: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "microG"
        col = page()
    }

    override fun onResume() {
        super.onResume()
        GoogleSigs.capture(this) // remember Google's signatures from the phone, if it has them
        render()
    }

    private fun render() {
        col.removeAllViews()
        col.label("microG (open-source Google services)", 18f, true)
        col.label("Install these into the sandbox so sandboxed apps can find \"Google Play services\". Downloaded from microg.org and checked against the repo hash.")
        val sig = GoogleSigs.has(this, "com.google.android.gms")
        col.label(
            if (sig) "Signature spoofing: READY (Google's signature was read from this phone)."
            else "Signature spoofing: NOT READY. This phone has no Google Play services to copy the signature from, so apps that verify Google's signature will refuse microG.",
        )
        col.label("Status: microG's background services are not virtualised yet, so sign-in / Maps / push may still not work inside the sandbox.")
        for ((pkg, name, desc) in MicroG.packages) {
            val inBox = BoxCore.get().registry().get(pkg) != null
            col.label(name, 17f, true)
            col.label("$desc\n$pkg   In sandbox: ${if (inBox) "yes" else "no"}")
            if (inBox) {
                col.button("Remove") { GuestInstaller.uninstall(pkg); render() }
            } else {
                col.button("Download and install") {
                    toast("Downloading...")
                    background({ MicroG.downloadAndInstall(this, pkg) }) { err ->
                        toast(if (err == null) "Installed $name" else "Failed: ${err.message}")
                        render()
                    }
                }
                col.button("Install from an APK file...") {
                    pickPkg = pkg
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), pick)
                }
            }
        }
    }

    @Deprecated("fine for a small host app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != pick || resultCode != RESULT_OK) return
        background({
            val tmp = File(cacheDir, "import.apk")
            val app = try {
                contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                GuestInstaller.installFromFile(this, tmp)
            } finally { tmp.delete() }
            if (app.pkg != pickPkg) { GuestInstaller.uninstall(app.pkg); error("That APK is ${app.pkg}, expected $pickPkg") }
        }) { err -> if (err != null) toast(err.message ?: "Failed"); render() }
    }
}
