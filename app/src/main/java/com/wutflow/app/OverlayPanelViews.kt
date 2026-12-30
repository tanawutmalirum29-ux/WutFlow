package com.wutflow.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One sticky title bar and tab strip. Only the body scrolls. */
internal class OverlayPanelViews(private val context: Context, private val isThai: () -> Boolean) {
    private val thai get() = isThai()
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    private fun tr(th: String, en: String) = if (thai) th else en
    private fun line(vertical: Boolean = false) = LinearLayout(context).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun weighted() = LinearLayout.LayoutParams(0, -1, 1f)

    fun shape(color: Int, radius: Int = 11, border: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (border != Color.TRANSPARENT) setStroke(dp(1), border)
    }

    private fun touch(color: Int, radius: Int, border: Int = Color.TRANSPARENT) =
        RippleDrawable(ColorStateList.valueOf(0x329F96FF), shape(color, radius, border), null)

    fun button(label: String, fill: Int, action: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        minimumHeight = dp(48)
        stateListAnimator = null
        elevation = 0f
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(0x88FFFFFF.toInt(), if (fill == ACCENT) INK else Color.WHITE)
        ))
        setPadding(dp(5), dp(4), dp(5), dp(4))
        background = touch(fill, 11, if (fill == SURFACE) LINE else Color.TRANSPARENT)
        setOnClickListener { action() }
    }

    /** Shared optional recorder control for every game. Snapshot on Start. */
    fun recordingCheckbox(prefs:android.content.SharedPreferences, changed:()->Unit) =
        android.widget.CheckBox(context).apply {
            text = tr("อัดหน้าจอเมื่อเริ่มฟังก์ชัน", "Record screen on start")
            textSize = 14f
            minHeight = dp(48)
            setTextColor(Color.WHITE)
            buttonTintList = ColorStateList.valueOf(ACCENT)
            isChecked = prefs.getBoolean("record_game",false)
            setOnCheckedChangeListener { _, value ->
                prefs.edit().putBoolean("record_game",value).apply()
                changed()
            }
        }

    fun recolor(button:Button,fill:Int) {
        button.background=touch(fill,11,if(fill==SURFACE)LINE else Color.TRANSPARENT)
    }

    fun note(message: String, emphasized: Boolean = false) = TextView(context).apply {
        text = message
        textSize = 13f
        setLineSpacing(dp(1).toFloat(), 1f)
        setTextColor(if (emphasized) GOLD else SECONDARY)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = shape(if (emphasized) 0xFF3D3040.toInt() else INSET)
        if (emphasized) accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun header(title: String, closeText: String, minimize: () -> Unit, stop: () -> Unit, drag: (View) -> Unit) =
        line().apply {
            val handle = button(title, INK, minimize).apply {
                contentDescription = title + tr(" • ลากย้าย / แตะย่อ", " • drag / tap to minimize")
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                textSize = 16f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, dp(8), 0)
                val logo = context.getDrawable(R.drawable.ic_wutflow)?.apply {
                    setBounds(0, 0, dp(32), dp(32))
                }
                val down = context.getDrawable(R.drawable.ic_down)?.apply {
                    setBounds(0, 0, dp(18), dp(18))
                    setTint(SECONDARY)
                }
                setCompoundDrawablesRelative(logo, null, down, null)
                compoundDrawablePadding = dp(5)
                drag(this)
            }
            addView(handle, weighted())
            val close = button(closeText, INK, stop).apply {
                contentDescription = tr("หยุดฉุกเฉิน / ปิดลอย", "Emergency stop / close overlay")
                val power = context.getDrawable(R.drawable.ic_power)?.apply {
                    setTint(CORAL)
                    setBounds(0, 0, dp(16), dp(16))
                }
                setCompoundDrawablesRelative(power, null, null, null)
                compoundDrawablePadding = dp(5)
                setTextColor(CORAL)
                setPadding(dp(8), 0, dp(6), 0)
            }
            addView(close, LinearLayout.LayoutParams(-2, -1))
        }

    private fun tabs(topics: List<OverlayTopic>, selected: OverlayTopic, choose: (OverlayTopic) -> Unit) =
        line().apply {
            background = shape(INSET, 13)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            for (topic in topics) {
                val current = topic == selected
                val tint = if (current) Color.WHITE else SECONDARY
                val tab = android.widget.ImageButton(context).apply {
                    isSelected = current
                    contentDescription = topic.label(thai)
                    tooltipText = topic.label(thai)
                    background = touch(if(current) PRIMARY else Color.TRANSPARENT,11)
                    val symbol=context.getDrawable(topic.icon)?.mutate()?.apply{setTint(tint)}
                    setImageDrawable(symbol)
                    scaleType=android.widget.ImageView.ScaleType.CENTER
                    minimumWidth=0
                    minimumHeight=dp(44)
                    setPadding(dp(4),dp(4),dp(4),dp(4))
                    setOnClickListener{choose(topic)}
                }
                addView(tab, LinearLayout.LayoutParams(0, dp(44), 1f))
            }
        }

    fun panel(title: String, topics: List<OverlayTopic>, selected: OverlayTopic,
              minimize: () -> Unit, stop: () -> Unit, drag: (View) -> Unit,
              choose: (OverlayTopic) -> Unit, body: LinearLayout,
              initialScroll:Int = 0, closeText:String=tr("ปิด W","Close W"), bindScroll:(ScrollView)->Unit = {}): View = line(vertical = true).apply {
        background = shape(INK, 20, LINE)
        setPadding(dp(10), dp(3), dp(10), dp(10))
        addView(header(title, closeText, minimize, stop, drag), LinearLayout.LayoutParams(-1, dp(48)))
        if (topics.isNotEmpty()) addView(tabs(topics, selected, choose), LinearLayout.LayoutParams(-1, -2))
        val scroll = object:ScrollView(context) {
            private var restore=true
            override fun onLayout(changed:Boolean,left:Int,top:Int,right:Int,bottom:Int) {
                super.onLayout(changed,left,top,right,bottom)
                if(restore) {
                    restore=false
                    scrollTo(0,initialScroll)
                }
            }
        }.apply {
            isFillViewport = false
            isScrollbarFadingEnabled = false
            clipToPadding = false
            body.setPadding(0, dp(4), 0, dp(2))
            addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
        }
        addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        bindScroll(scroll)
    }

    companion object {
        val INK = 0xFF191933.toInt()
        val SURFACE = 0xFF2D2D50.toInt()
        val INSET = 0xFF101129.toInt()
        val LINE = 0xFF484969.toInt()
        val PRIMARY = 0xFF5B4BCE.toInt()
        val ACCENT = 0xFFFFC268.toInt()
        val SECONDARY = 0xFFC9C9E4.toInt()
        val GOLD = 0xFFFFD38B.toInt()
        val CORAL = 0xFFFF9CAF.toInt()
    }
}

internal fun Button.withIcon(resource: Int) = apply {
    val icon = context.getDrawable(resource)?.apply { setTint(currentTextColor) }
    setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
    compoundDrawablePadding = (8 * resources.displayMetrics.density).toInt()
    gravity = Gravity.START or Gravity.CENTER_VERTICAL
    setPadding(compoundDrawablePadding * 2, paddingTop, compoundDrawablePadding, paddingBottom)
}
