package dev.nekobox.ui

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import dev.nekobox.core.BoxCore
import dev.nekobox.core.GuestInstaller

/** Copies Google Play services / Services Framework / Play Store from the phone into the sandbox. */
class GmsManagerActivity : Activity() {
    private val gms = listOf(
        "com.google.android.gms" to "Google Play services",
        "com.google.android.gsf" to "Google Services Framework",
        "com.android.vending" to "Google Play Store",
    )
    private lateinit var col: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "GMS Manager"
        col = page()
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        col.removeAllViews()
        col.label("Sandboxed apps that need Google sign-in, Maps or push use these copies. Each must exist on the phone to be imported.")
        col.label("Honest caveat: a copied Play services usually cannot register as the system GMS. Expect partial results.")
        for ((pkg, name) in gms) {
            val inBox = BoxCore.get().registry().get(pkg) != null
            val onPhone = try { packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }
            col.label(name, 17f, true)
            col.label("$pkg\nOn phone: ${if (onPhone) "yes" else "no"}   In sandbox: ${if (inBox) "yes" else "no"}")
            if (inBox) col.button("Remove from sandbox") { GuestInstaller.uninstall(pkg); render() }
            else if (onPhone) col.button("Install into sandbox") {
                toast("Importing...")
                background({ GuestInstaller.installFromInstalled(this, pkg) }) { err ->
                    if (err != null) toast("Failed: ${err.message}")
                    render()
                }
            }
        }
    }
}
