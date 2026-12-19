package nafa.nekolabs.nekocore.ui

import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.EditText
import nafa.nekolabs.nekocore.core.NekoDocuments

/**
 * NekoCore's answer to the system "save as" / "choose folder" dialogs (ACTION_CREATE_DOCUMENT and
 * ACTION_OPEN_DOCUMENT_TREE), so browsers save into NekoCore storage and not the phone's.
 */
class SafActivity : ThemedActivity() {
    private val grant = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val create = intent.getStringExtra("action") == Intent.ACTION_CREATE_DOCUMENT
        val col = page()
        col.label(if (create) "Save to NekoCore storage" else "Choose a NekoCore folder", 20f, true)
        val folders = listOf("Download", "Documents", "Pictures", "Movies", "Music", "DCIM", "")
        if (create) {
            val name = EditText(this).apply { setText(intent.getStringExtra("name") ?: "file"); setSingleLine() }
            col.addView(name)
            col.label("Folder")
            folders.forEach { f ->
                col.button(if (f.isEmpty()) "NekoCore storage (top level)" else f) { saveTo(f, name.text.toString().trim().ifEmpty { "file" }) }
            }
            col.label("Or save outside NekoCore")
            col.button("Phone system storage...") {
                val fileName = name.text.toString().trim().ifEmpty { "file" }
                startActivityForResult(
                    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(intent.getStringExtra("type") ?: "*/*").putExtra(Intent.EXTRA_TITLE, fileName), REAL
                )
            }
        } else {
            col.label("Apps will be able to read and write inside the folder you pick.")
            folders.forEach { f ->
                col.button(if (f.isEmpty()) "Whole NekoCore storage" else f) { pickTree(f) }
            }
            col.label("Or choose outside NekoCore")
            col.button("Phone system storage...") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REAL) }
        }
        col.button("Cancel") { setResult(RESULT_CANCELED); finish() }
    }

    /** Result of the phone's own (real) folder / save-as picker: hand it to the app that asked. */
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REAL) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return // stay on this screen so another choice can be made
        // The picked folder is granted to NekoCore itself; apps inside share its uid.
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Throwable) {}
        setResult(RESULT_OK, Intent().setData(uri).addFlags(grant))
        finish()
    }

    private fun docId(folder: String) = if (folder.isEmpty()) "root" else "root/$folder"

    private fun pickTree(folder: String) {
        val uri = DocumentsContract.buildTreeDocumentUri(NekoDocuments.AUTHORITY, docId(folder))
        setResult(RESULT_OK, Intent().setData(uri).addFlags(grant))
        finish()
    }

    private fun saveTo(folder: String, name: String) {
        try {
            val parent = DocumentsContract.buildDocumentUri(NekoDocuments.AUTHORITY, docId(folder))
            val mime = intent.getStringExtra("type")?.takeIf { it != "*/*" } ?: "application/octet-stream"
            val doc = DocumentsContract.createDocument(contentResolver, parent, mime, name)
            if (doc == null) { toast("Could not create the file"); return }
            setResult(RESULT_OK, Intent().setData(doc).addFlags(grant))
            finish()
        } catch (t: Throwable) {
            toast("Save failed: $t")
        }
    }

    private companion object { const val REAL = 7001 }
}
