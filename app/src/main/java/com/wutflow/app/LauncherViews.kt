package com.wutflow.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.wutflow.app.WutStyle.ink
import com.wutflow.app.WutStyle.muted
import com.wutflow.app.WutStyle.primary
import com.wutflow.app.WutStyle.px
import com.wutflow.app.WutStyle.ripple
import com.wutflow.app.WutStyle.rounded
import com.wutflow.app.WutStyle.soft
import com.wutflow.app.WutStyle.styleButton
import com.wutflow.app.WutStyle.symbol

/** Shared navigation and launch actions for portrait and wide displays. */
internal class LauncherViews(private val context: Context, private val thai: Boolean) {
    private fun dp(n: Int) = context.px(n)
    private fun tr(th: String, en: String) = if (thai) th else en
    private fun line(vertical: Boolean = false) = LinearLayout(context).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun text(value: String, size: Float, color: Int = ink, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
    private fun action(title: String, onClick: () -> Unit) = Button(context).apply {
        text = title
        textSize = 14f
        styleButton()
        setOnClickListener { onClick() }
    }

    fun header(debug: Boolean, wide: Boolean, changeLanguage: () -> Unit, changeMode: (Boolean) -> Unit): View {
        val top = line().apply {
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_wutflow) }, dp(38), dp(38))
            addView(text("WutFlow", 23f, ink, true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(9) })
            addView(text("v" + BuildConfig.VERSION_NAME, 12f, muted).apply {
                setPadding(dp(8), dp(5), 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(action(tr("EN", "ไทย"), changeLanguage).apply {
                styleButton(Color.WHITE, primary)
                symbol(R.drawable.ic_globe, primary, 18)
                contentDescription = tr("Switch to English", "เปลี่ยนเป็นภาษาไทย")
            })
        }
        val modes = line().apply {
            background = context.rounded(0xFFE7E7F5.toInt(), 19)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            listOf(tr("ทั่วไป", "General"), "Debug").forEachIndexed { i, name ->
                val chosen = debug == (i == 1)
                val color = if (chosen) Color.WHITE else muted
                addView(action(name) { if (!chosen) changeMode(i == 1) }.apply {
                    isSelected = chosen
                    styleButton(if (chosen) primary else Color.TRANSPARENT, color, 15)
                    symbol(if (i == 0) R.drawable.ic_game else R.drawable.ic_tools, color)
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
        return line(!wide).apply {
            setPadding(0, dp(8), 0, dp(14))
            if (wide) {
                addView(top, LinearLayout.LayoutParams(0, -2, 1f))
                addView(modes, LinearLayout.LayoutParams(dp(300), -2).apply { marginStart = dp(20) })
            } else {
                addView(top, -1, -2)
                addView(modes, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            }
        }
    }

    fun banner(debug: Boolean, running: Boolean, title: String, enabled: Boolean, onClick: () -> Unit): View =
        line(true).apply {
            val night = 0xFF27244E.toInt()
            background = context.rounded(night, 24)
            clipToOutline = true
            // Both layers must have a bounded height. A match-parent scrim can consume
            // the remaining window height during a ScrollView measurement pass.
            val artHeight = dp(150)
            val landscape = FrameLayout(context).apply {
                addView(ImageView(context).apply {
                    background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                        intArrayOf(night, 0xFF504697.toInt(), 0xFF373273.toInt()))
                    setImageResource(R.drawable.night_farm)
                    scaleType = ImageView.ScaleType.FIT_END
                }, FrameLayout.LayoutParams(-1, artHeight, Gravity.END or Gravity.BOTTOM))
                addView(View(context).apply {
                    background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(night, night, 0xD927244E.toInt(), 0x4727244E, 0x0027244E, 0x0027244E, 0x0027244E))
                }, FrameLayout.LayoutParams(-1, artHeight, Gravity.START or Gravity.BOTTOM))
                val captions = line(true).apply {
                    setPadding(dp(18), dp(19), 0, dp(15))
                    addView(text(if (running) tr("●  W เปิดอยู่", "●  W is on") else tr("○  W ปิดอยู่", "○  W is off"),
                        12f, if (running) 0xFF8BFFCE.toInt() else WutStyle.amber, true).apply {
                        background = context.rounded(0x3C09091B, 14)
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                    }, -2, -2)
                    addView(text(if (debug) "Studio" else "Hay Day", 30f, Color.WHITE, true).apply {
                        setPadding(0, dp(7), 0, 0)
                    }, -2, -2)
                    addView(text(if (debug) tr("จับภาพและทดสอบ", "Capture & test")
                        else tr("สแกนและเก็บเกี่ยว", "Scan & harvest"), 13f, 0xFFE2DEFF.toInt()), -2, -2)
                }
                addView(captions, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
            }
            addView(landscape, -1, -2)
            addView(action(title, onClick).apply {
                styleButton(if (debug && running) 0xFFFFD3E0.toInt() else WutStyle.amber, ink, 16)
                symbol(if (!running) R.drawable.ic_play else if (debug) R.drawable.ic_power else R.drawable.ic_game, ink)
                typeface = Typeface.DEFAULT_BOLD
                textSize = 16f
                isEnabled = enabled
                setPadding(dp(18), dp(10), dp(18), dp(10))
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(15), 0, dp(15), dp(15)) })
        }

    fun shortcut(title: String, icon: Int, index: Int, open: () -> Unit): View = action(title, open).apply {
        val tint = listOf(primary, 0xFFB54A33.toInt(), 0xFF20618E.toInt(), 0xFF973F78.toInt())[index]
        val fill = listOf(soft, 0xFFFFE8D9.toInt(), 0xFFDCEDFD.toInt(), 0xFFFFE0EF.toInt())[index]
        styleButton(fill, ink, 18)
        symbol(icon, tint, 24, true)
        textSize = 13f
        setPadding(dp(2), dp(13), dp(2), dp(11))
    }

    fun row(title: String, icon: Int, subtitle: String? = null, good: Boolean = false,
            action: () -> Unit) = line().apply {
        background = context.ripple(Color.WHITE)
        setPadding(dp(10), dp(9), dp(12), dp(9))
        val tint = if (good) 0xFF15735C.toInt() else primary
        addView(ImageView(context).apply {
            background = context.rounded(if (good) 0xFFD7F6E9.toInt() else soft, 12)
            setImageResource(if (good) R.drawable.ic_checked else icon)
            if (!good) setColorFilter(tint)
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }, dp(38), dp(38))
        addView(line(true).apply {
            setPadding(dp(12), 0, dp(4), 0)
            addView(text(title, 15f, ink, true))
            if (subtitle != null) addView(text(subtitle, 13f, muted))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_right)
            setColorFilter(muted)
        }, dp(19), dp(19))
        isFocusable = true
        setOnClickListener { action() }
    }

    fun nav(page: Int, choose: (Int) -> Unit): View = line().apply {
        setBackgroundColor(Color.WHITE)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        val icons = listOf(R.drawable.ic_home, R.drawable.ic_profiles, R.drawable.ic_settings)
        listOf(tr("หน้าหลัก", "Home"), tr("โปรไฟล์", "Profile"), tr("ระบบ", "System")).forEachIndexed { i, name ->
            val color = if (page == i) primary else muted
            addView(action(name) { choose(i) }.apply {
                styleButton(if (page == i) soft else Color.TRANSPARENT, color)
                isSelected = page == i
                symbol(icons[i], color, 19, true)
                textSize = 13f
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }
}
