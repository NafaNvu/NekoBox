package dev.nekobox.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import dev.nekobox.core.BoxCore
import dev.nekobox.core.GuestApp
import dev.nekobox.core.GuestInstaller

class MainActivity : Activity() {
    private lateinit var list: ListView
    private var apps: List<GuestApp> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "NekoBox"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(label: String, cls: Class<*>) {
            bar.addView(android.widget.Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { startActivity(Intent(this@MainActivity, cls)) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        add("+ App", AddAppActivity::class.java)
        add("GMS", GmsManagerActivity::class.java)
        add("Xposed", XposedActivity::class.java)
        list = ListView(this)
        root.addView(bar)
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        list.setOnItemClickListener { _, _, i, _ -> launch(apps[i]) }
        list.setOnItemLongClickListener { _, _, i, _ -> menu(apps[i]); true }
    }

    override fun onResume() {
        super.onResume()
        apps = BoxCore.get().registry().apps().sortedBy { it.label().lowercase() }
        list.adapter = ArrayAdapter(
            this, android.R.layout.simple_list_item_1,
            if (apps.isEmpty()) listOf("Nothing here yet. Tap \"+ App\".") else apps.map { "${it.label()}\n${it.pkg}" },
        )
        if (apps.isEmpty()) list.setOnItemClickListener { _, _, _, _ -> startActivity(Intent(this, AddAppActivity::class.java)) }
        else list.setOnItemClickListener { _, _, i, _ -> launch(apps[i]) }
    }

    private fun launch(app: GuestApp) {
        background({ BoxCore.get().launch(app.pkg) }) { err -> err?.let { toast("Launch failed: ${it.message}") } }
    }

    private fun menu(app: GuestApp) {
        val xp = if (app.xposed()) "Xposed: ON (tap to turn off)" else "Xposed: OFF (tap to turn on)"
        val items = arrayOf("Launch", "Storage access", "Fake location", xp, "Force stop", "Remove from sandbox (deletes its data)")
        AlertDialog.Builder(this).setTitle(app.label()).setItems(items) { _, w ->
            when (w) {
                0 -> launch(app)
                1 -> startActivity(Intent(this, StorageSettingsActivity::class.java).putExtra("pkg", app.pkg))
                2 -> startActivity(Intent(this, FakeLocationActivity::class.java).putExtra("pkg", app.pkg))
                3 -> { BoxCore.get().registry().update(app.pkg, "xposed", !app.xposed()); toast("Takes effect on next launch"); onResume() }
                4 -> BoxCore.get().stop(app.pkg)
                5 -> AlertDialog.Builder(this).setMessage("Delete ${app.label()} and ALL its sandbox data?")
                    .setPositiveButton("Delete") { _, _ -> GuestInstaller.uninstall(app.pkg); onResume() }
                    .setNegativeButton("Cancel", null).show()
            }
        }.show()
    }
}
