package com.sarif.auto

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton

/**
 * Same header extras on every tab: theme toggle + profile avatar (top right) and the
 * "⚠ Expires … / Renew" line. Home has them in XML; the other tabs get them added here,
 * into the views tagged headerTopRow / headerBox.
 */
object HeaderChrome {
    private const val TAG_WARN = "headerChromeWarning"

    /** Adds the extras to a tab's header once. */
    fun attach(fragment: Fragment, root: View) {
        val ctx = fragment.requireContext()
        val row = root.findViewById<LinearLayout>(R.id.headerTopRow) ?: return
        val box = root.findViewById<LinearLayout>(R.id.headerBox) ?: return
        if (box.findViewWithTag<View>(TAG_WARN) != null) return
        val d = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()

        val theme = ImageButton(ctx).apply {
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_theme_toggle)
            setPadding(px(11), px(11), px(11), px(11))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            imageTintList = ContextCompat.getColorStateList(ctx, R.color.sarif_accent)
            val dark = ThemeHelper.isDarkMode(ctx)
            setImageResource(if (dark) R.drawable.ic_theme_sun else R.drawable.ic_theme_moon)
            contentDescription = ctx.getString(if (dark) R.string.label_theme_to_light_cd else R.string.label_theme_to_dark_cd)
            setOnClickListener {
                ThemeHelper.toggleDarkLight(ctx)
                fragment.activity?.recreate()
            }
        }
        row.addView(theme, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(8) })

        val avatar = TextView(ctx).apply {
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_avatar_circle)
            gravity = Gravity.CENTER
            text = ProfileSheet.initial(SecurePrefs(ctx))
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            contentDescription = "Profile"
            setOnClickListener { v -> (fragment.activity as? DashboardActivity)?.let { ProfileSheet.show(it, v) } }
        }
        row.addView(avatar, LinearLayout.LayoutParams(px(44), px(44)).apply { marginStart = px(8) })

        val warn = LinearLayout(ctx).apply {
            tag = TAG_WARN
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val text = TextView(ctx).apply {
            setTextColor(Color.parseColor("#FFB4AB"))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }
        warn.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        val renew = MaterialButton(ctx).apply {
            this.text = ctx.getString(R.string.btn_renew)
            isAllCaps = false
            insetTop = 0; insetBottom = 0
            minWidth = 0
            setPadding(px(18), 0, px(18), 0)
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#D32F2F"))
            cornerRadius = px(20)
        }
        warn.addView(renew, LinearLayout.LayoutParams(-2, px(40)).apply { marginStart = px(8) })
        box.addView(warn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        refresh(root)
    }

    /** Re-reads the license state into the warning line added by [attach]. */
    fun refresh(root: View?) {
        val warn = root?.findViewWithTag<LinearLayout>(TAG_WARN) ?: return
        bindWarning(warn, warn.getChildAt(0) as TextView, warn.getChildAt(1))
    }

    /** Shows "⚠ <status>" + Renew while the license is ending / expired; hidden when OK. */
    fun bindWarning(row: View, text: TextView, renew: View): BillingStatus.Status {
        val ctx = row.context
        val status = BillingStatus.current(ctx)
        val show = status.level != BillingStatus.Level.OK
        row.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            text.text = "⚠ " + status.text
            renew.setOnClickListener { ctx.startActivity(Intent(ctx, LicenseActivity::class.java)) }
        }
        return status
    }
}
