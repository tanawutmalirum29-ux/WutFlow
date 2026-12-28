package com.wutflow.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

internal object WutStyle {
    val ink = 0xFF1D1C3D.toInt()
    val muted = 0xFF60617D.toInt()
    val canvas = 0xFFF5F5FC.toInt()
    val primary = 0xFF5947CD.toInt()
    val soft = 0xFFE9E7FF.toInt()
    val line = 0xFFE2E2F0.toInt()
    val amber = 0xFFFFC56F.toInt()
    val rose = 0xFFAB3153.toInt()

    fun Context.px(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    fun Context.rounded(color: Int, radius: Int = 14, edge: Int = Color.TRANSPARENT) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = px(radius).toFloat()
            if (edge != Color.TRANSPARENT) setStroke(px(1), edge)
        }

    fun Context.ripple(color: Int, radius: Int = 14, edge: Int = Color.TRANSPARENT) =
        RippleDrawable(ColorStateList.valueOf(0x32746BDE), rounded(color, radius, edge), null)

    fun Button.styleButton(fill: Int = soft, tint: Int = ink, radius: Int = 14) = apply {
        stateListAnimator = null
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = context.px(48)
        minimumHeight = minHeight
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        backgroundTintList = null
        background = context.ripple(fill, radius)
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf((tint and 0xffffff) or 0x77000000, tint)))
        setPadding(context.px(10), context.px(7), context.px(10), context.px(7))
    }

    fun TextView.symbol(res: Int, tint: Int, size: Int = 20, top: Boolean = false) = apply {
        val glyph = context.getDrawable(res)?.mutate()?.apply {
            setBounds(0, 0, context.px(size), context.px(size))
            setTint(tint)
        }
        compoundDrawablePadding = context.px(if (top) 3 else 8)
        if (top) setCompoundDrawables(null, glyph, null, null)
        else setCompoundDrawablesRelative(glyph, null, null, null)
    }

    fun Button.actionStyle(primary: Boolean = false, danger: Boolean = false) = styleButton(
        when {
            danger -> 0xFFFFE3E9.toInt()
            primary -> WutStyle.primary
            else -> soft
        },
        when {
            danger -> rose
            primary -> Color.WHITE
            else -> ink
        }
    )

    fun TextView.information() = apply {
        background = context.rounded(Color.WHITE)
        setTextColor(ink)
        setPadding(context.px(14), context.px(12), context.px(14), context.px(12))
        setLineSpacing(context.px(2).toFloat(), 1f)
    }

    fun android.app.Activity.toolbar(title: String, back: String, detail: String? = null,
                                     enabled: Boolean = true, onBack: () -> Unit = { finish() }) =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), px(8), px(10), px(10))
            addView(android.widget.ImageButton(context).apply {
                setImageResource(R.drawable.ic_back)
                setColorFilter(primary)
                background = context.ripple(Color.WHITE, 16, line)
                contentDescription = back
                isEnabled = enabled
                setOnClickListener { onBack() }
            }, px(48), px(48))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), 0, 0, 0)
                addView(TextView(context).apply {
                    text = title
                    textSize = 21f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(ink)
                })
                if (detail != null) addView(TextView(context).apply {
                    text = detail
                    textSize = 13f
                    setTextColor(muted)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
}
