package nafa.nekolabs.nekocore.ui

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Switch
import nafa.nekolabs.nekocore.core.BoxCore

class FakeLocationActivity : ThemedActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: return finish()
        val reg = BoxCore.get().registry()
        val app = reg.get(pkg) ?: return finish()
        val f = app.fake()
        title = "Fake location: ${app.label()}"
        val col = page()

        fun field(name: String, v: Double): EditText {
            col.label(name)
            return EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                setText(v.toString())
                col.addView(this)
            }
        }
        val on = Switch(this).apply { text = "Use fake location for this app"; isChecked = f.on; col.addView(this) }
        val lat = field("Latitude (-90..90)", f.lat)
        val lng = field("Longitude (-180..180)", f.lng)
        val alt = field("Altitude (m)", f.alt)
        val acc = field("Accuracy (m)", f.accuracy)
        col.label("Only affects this sandboxed app. Restart it to re-request location. The phone's real location is not changed.")
        col.button("Save") {
            val la = lat.text.toString().toDoubleOrNull()
            val lo = lng.text.toString().toDoubleOrNull()
            if (la == null || lo == null || la !in -90.0..90.0 || lo !in -180.0..180.0) { toast("Invalid coordinates"); return@button }
            f.on = on.isChecked; f.lat = la; f.lng = lo
            f.alt = alt.text.toString().toDoubleOrNull() ?: 0.0
            f.accuracy = acc.text.toString().toDoubleOrNull()?.coerceAtLeast(1.0) ?: 5.0
            reg.setFake(pkg, f)
            toast("Saved"); finish()
        }
    }
}
