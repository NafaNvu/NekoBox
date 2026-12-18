package nafa.nekolabs.nekocore.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class SheetItem(val icon: Int, val label: String, val danger: Boolean = false, val action: () -> Unit)

/** Dark bottom sheet: header (app icon + name) followed by icon rows. */
fun Activity.sheet(title: String, subtitle: String?, headIcon: Drawable?, items: List<SheetItem>) {
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val r = dp(24).toFloat()
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Theme.sheet(this@sheet))
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        setPadding(dp(8), dp(18), dp(8), dp(20))
    }

    val head = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(14), dp(12))
    }
    head.addView(ImageView(this).apply {
        setImageDrawable(headIcon ?: GradientDrawable().apply { setColor(0x44FFFFFF); cornerRadius = dp(12).toFloat() })
    }, LinearLayout.LayoutParams(dp(48), dp(48)))
    val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
    names.addView(TextView(this).apply { text = title; textSize = 18f; setTextColor(Theme.text(this@sheet)); setSingleLine() })
    if (subtitle != null) names.addView(TextView(this).apply { text = subtitle; textSize = 12f; setTextColor(Theme.subText(this@sheet)); setSingleLine() })
    head.addView(names)
    card.addView(head)

    val tv = TypedValue()
    theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
    for (item in items) {
        val tint = if (item.danger) 0xFFFF6B6B.toInt() else Theme.accent(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            setBackgroundResource(tv.resourceId)
            setOnClickListener { d.dismiss(); item.action() }
        }
        row.addView(ImageView(this).apply { setImageResource(item.icon); setColorFilter(tint) }, LinearLayout.LayoutParams(dp(24), dp(24)))
        row.addView(TextView(this).apply {
            text = item.label; textSize = 16f
            setTextColor(if (item.danger) 0xFFFF8A8A.toInt() else Theme.text(this@sheet))
            setPadding(dp(18), 0, 0, 0)
        })
        card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    d.setContentView(card)
    d.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setGravity(Gravity.BOTTOM)
    }
    d.show()
}
