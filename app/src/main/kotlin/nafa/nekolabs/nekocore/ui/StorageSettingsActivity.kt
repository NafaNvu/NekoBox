package nafa.nekolabs.nekocore.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import nafa.nekolabs.nekocore.core.BoxCore
import nafa.nekolabs.nekocore.nativebridge.NativeCore

/** How much of the phone's real shared storage the guest can see. Its private data is always virtual. */
class StorageSettingsActivity : ThemedActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: return finish()
        val reg = BoxCore.get().registry()
        val app = reg.get(pkg) ?: return finish()
        title = "Storage: ${app.label()}"
        val col = page()

        col.label("NekoCore has its own phone storage, shared by all apps inside it. A file manager here opens it instead of the real phone storage:")
        col.label(BoxCore.get().sharedStorage().path, bold = true)
        col.label("Where apps keep their private data (all apps):", bold = true)
        val core = BoxCore.get()
        val dataGroup = RadioGroup(this)
        dataGroup.addView(RadioButton(this).apply {
            id = 201; text = "Private (default): hidden inside NekoCore, only visible with root"; isChecked = !core.dataVisible()
        })
        dataGroup.addView(RadioButton(this).apply {
            id = 202; text = "Visible: in Android/data/$packageName/virtual, browsable with a file manager (no root needed)"; isChecked = core.dataVisible()
        })
        col.addView(dataGroup)
        col.label("Visible mode may break apps that run code from their data folder, because that storage can be mounted no-exec. Data is moved when an app next starts.")
        col.label("Choose how much of the REAL phone storage this app can also see:")
        val group = RadioGroup(this)
        val modes = listOf(
            NativeCore.ISOLATED to "NekoCore storage only (recommended): real phone storage is invisible",
            NativeCore.HYBRID to "Hybrid: real DCIM, Download, Pictures, Music, Movies, Documents; everything else is NekoCore storage",
            NativeCore.PASSTHROUGH to "Full access: whole real /sdcard (only Android/data and private data stay virtual)",
        )
        modes.forEach { (m, text) ->
            group.addView(RadioButton(this).apply { id = 100 + m; this.text = text; isChecked = app.sharedMode() == m })
        }
        col.addView(group)

        col.label("Extra real folders to expose in Hybrid mode (one per line, relative to /sdcard):", bold = true)
        val extra = EditText(this).apply {
            setText((0 until app.passthrough().length()).joinToString("\n") { app.passthrough().optString(it) })
            minLines = 3
            hint = "WhatsApp/Media\nTelegram"
        }
        col.addView(extra)

        col.label(
            if (hasAllFiles()) "All-files access: granted to NekoCore" else "All-files access: NOT granted. Without it the sandbox cannot read real storage (Android 11+).",
        )
        col.button("Open all-files access settings") {
            if (Build.VERSION.SDK_INT >= 30) startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }
        col.button("Save") {
            core.setDataVisible(dataGroup.checkedRadioButtonId == 202)
            reg.update(pkg, "sharedMode", group.checkedRadioButtonId - 100)
            reg.setPassthrough(pkg, extra.text.lines().map { it.trim() }.filter { it.isNotEmpty() })
            toast("Saved. Restart the app inside the sandbox to apply.")
            finish()
        }
    }

    private fun hasAllFiles() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
}
