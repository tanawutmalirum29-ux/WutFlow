package com.wutflow.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The launcher is shared by both in-app modes and is independent of the APK build type. */
internal class LauncherViews(private val context: Context, private val thai: Boolean) {
    private val ink = Color.rgb(19, 54, 47)
    private val green = Color.rgb(22, 116, 84)
    private val muted = Color.rgb(76, 103, 93)
    private val small = context.resources.configuration.screenHeightDp < 500
    private fun dp(n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    private fun tr(th: String, en: String) = if (thai) th else en
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun ripple(shape: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(0x22004536), shape, null)
    private fun line(vertical: Boolean = false) = LinearLayout(context).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun text(value: String, size: Float, color: Int = ink, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    private fun action(title: String, onClick: () -> Unit) = Button(context).apply {
        text = title
        textSize = 15f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        setOnClickListener { onClick() }
    }

    fun header(debug: Boolean, changeLanguage: () -> Unit, changeMode: (Boolean) -> Unit): View {
        val top = line().apply {
            setPadding(dp(16), dp(if (small) 0 else 6), dp(16), dp(if (small) 0 else 6))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_wutflow)
                background = rounded(ink, 11)
                clipToOutline = true
            }, dp(36), dp(36))
            addView(text("WutFlow", 24f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(10)
            })
            addView(action(tr("EN", "ไทย"), changeLanguage).apply {
                setTextColor(Color.WHITE)
                background = ripple(rounded(0x1FFFFFFF, 16))
                contentDescription = tr("Switch to English", "เปลี่ยนเป็นภาษาไทย")
            }, LinearLayout.LayoutParams(dp(56), -2))
        }
        val modes = line().apply {
            background = rounded(Color.rgb(221, 235, 227), 20)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            listOf(tr("ทั่วไป", "General"), "Debug").forEachIndexed { i, name ->
                val chosen = debug == (i == 1)
                addView(action(name) { if (!chosen) changeMode(i == 1) }.apply {
                    isSelected = chosen
                    background = ripple(rounded(if (chosen) Color.WHITE else Color.TRANSPARENT, 16))
                    setTextColor(if (chosen) green else muted)
                    if (chosen) elevation = dp(2).toFloat()
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
        return line(true).apply {
            top.setBackgroundColor(Color.rgb(16, 38, 33))
            addView(top, -1, -2)
            addView(modes, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(16), dp(if (small) 5 else 14), dp(16), dp(if (small) 5 else 12))
            })
        }
    }

    fun banner(): View {
        val heading = tr("W ลอยบนเกม", "Floating W")
        if (small || context.resources.configuration.fontScale > 1.2f ||
            context.resources.configuration.screenWidthDp < 340) return text(heading, 22f, ink, true)
        return FrameLayout(context).apply {
            background = rounded(Color.rgb(214, 242, 243), 22)
            clipToOutline = true
            addView(ImageView(context).apply {
                setImageResource(R.drawable.farm_hills)
                scaleType = ImageView.ScaleType.FIT_XY
            }, -1, dp(122))
            addView(text(heading, if (thai) 23f else 19f, ink, true).apply {
                setPadding(dp(16), dp(13), 0, 0)
            })
        }
    }

}
