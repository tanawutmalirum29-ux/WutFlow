package com.wutflow.app.pool

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import com.wutflow.app.OverlayBounds
import com.wutflow.app.OverlayPanelViews
import com.wutflow.app.OverlayPosition
import com.wutflow.app.OverlayPoint
import kotlin.math.roundToInt

/** WP only. The monitoring strip pauses capture while it is being touched.
 * The shot button needs its own small window so a tap leaves the strip idle. */
internal class PoolShotWindow(private val context:Context) {
    private val wm=requireNotNull(context.getSystemService(WindowManager::class.java))
    // Keep manual drags for redraws in this session only. Old saved
    // positions must not displace the next session's initial anchors.
    private val positions=mutableMapOf<String,OverlayPosition>()
    private var recheck:(()->Unit)?=null
    fun resetPositions() { positions.clear() }
    fun reposition() { recheck?.invoke() }
    private var button:Button?=null
    private var window:View?=null
    private val density=context.resources.displayMetrics.density
    private fun dp(n:Int)=(n*density).roundToInt().coerceAtLeast(1)
    private val size=dp(48)
    private val circle=GradientDrawable().apply {
        shape=GradientDrawable.OVAL
        setColor(OverlayPanelViews.INK)
    }

    fun refresh(ready:Boolean) {
        val b=button ?: return
        val tint=when {
            b.text=="■" -> 0xFFFF736C.toInt()
            !PoolPowerAccess.connected -> OverlayPanelViews.ACCENT
            ready -> 0xFF70F2B1.toInt()
            else -> Color.WHITE
        }
        if (b.currentTextColor!=tint || b.tag==null) {
            b.tag=tint
            b.setTextColor(tint)
            circle.setStroke(dp(2),tint)
        }
    }

    private fun box(view:View):Rect {
        val p=IntArray(2)
        view.getLocationOnScreen(p)
        return Rect(p[0],p[1],p[0]+view.width,p[1]+view.height)
    }

    fun obstacles(strip:View):Pair<Rect,Rect>? {
        val b=button ?: return null
        if (!b.isAttachedToWindow || !strip.isAttachedToWindow || !b.isLaidOut || !strip.isLaidOut) return null
        return box(window ?: b) to box(strip)
    }

    @SuppressLint("RtlHardcoded","ClickableViewAccessibility")
    fun attach(width:Int,height:Int,strip:View,emergency:(()->Unit)?=null,editor:Boolean=false,
               avoidStop:(()->Rect?)?=null,powerRow:PoolQuickLevels?=null,
               click:(Rect,Rect)->Unit) {
        detach()
        val buttonGap=dp(3)
        val powerWidth=minOf(dp(144),(width-size-buttonGap).coerceAtLeast(1))
        val totalWidth=if(powerRow==null) size else size+powerWidth+buttonGap
        val bounds=OverlayBounds(width,height,totalWidth,size)
        val key=(if (avoidStop==null) "shot-" else "solo-w-")+bounds.orientationKey
        // A manually moved W can cover the gauge or spin marker. The
        // emergency button is fixed, so give it an independent position.
        val start=bounds.project(if (emergency!=null) {
            if(editor) WpOverlayPlacement.shotStart else OverlayPosition(.24f,0f)
        } else positions[key] ?: WpOverlayPlacement.shotStart)
        val lp=WindowManager.LayoutParams(totalWidth,size,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            title="WutFlow WP shot"
            gravity=Gravity.TOP or Gravity.LEFT
            x=start.x
            y=start.y
        }
        val b=Button(context).apply {
            text=if (emergency==null) "W" else "■"
            contentDescription=if (emergency!=null) "หยุดฉุกเฉิน WP" else context.getString(com.wutflow.app.R.string.pool_shot_button)
            isAllCaps=false
            setTypeface(Typeface.DEFAULT,Typeface.BOLD)
            textSize=23f
            includeFontPadding=false
            gravity=Gravity.CENTER
            setPadding(0,0,0,0)
            minWidth=0
            minHeight=0
            stateListAnimator=null
            background=circle
            setOnClickListener {
                if (emergency!=null) emergency()
                else if (it===button && it.isAttachedToWindow && strip.isAttachedToWindow) click(box(window ?: it),box(strip))
            }
        }
        val group=if(powerRow==null) b else LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER_VERTICAL
            addView(b,LinearLayout.LayoutParams(size,size))
            addView(powerRow,LinearLayout.LayoutParams(powerWidth,dp(29)).apply { marginStart=buttonGap })
        }
        val touch=ShotTouch(ViewConfiguration.get(context).scaledTouchSlop)
        var originX=0
        var originY=0
        fun move(x:Int,y:Int) {
            val point=bounds.clamp(x,y)
            lp.x=point.x
            lp.y=point.y
            if (button===b && b.isAttachedToWindow) wm.updateViewLayout(group,lp)
        }
        fun avoidStrip() {
            if (button!==b || !b.isAttachedToWindow || !strip.isAttachedToWindow) return
            if(!group.isLaidOut || !strip.isLaidOut)return
            val current=box(group)
            // LayoutParams are relative to the usable display; the actual
            // view locations can include system-bar insets.
            val ox=current.left-lp.x
            val oy=current.top-lp.y
            val obstacles=listOfNotNull(box(strip),avoidStop?.invoke()).map {
                WpOverlayPlacement.Box(it.left-ox,it.top-oy,it.right-ox,it.bottom-oy)
            }
            val point=WpOverlayPlacement.avoid(bounds,totalWidth,size,OverlayPoint(lp.x,lp.y),obstacles,dp(3))
            if(point.x!=lp.x || point.y!=lp.y)move(point.x,point.y)
        }
        b.setOnTouchListener { view,event ->
            if (button!==view) return@setOnTouchListener true
            if (emergency!=null) {
                if (event.actionMasked==MotionEvent.ACTION_DOWN) emergency()
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    originX=lp.x
                    originY=lp.y
                    touch.down(event.rawX,event.rawY)
                    view.isPressed=true
                    view.alpha=.8f
                }
                MotionEvent.ACTION_UP,MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.historySize) {
                        touch.move(event.getHistoricalX(i)+event.rawX-event.x,event.getHistoricalY(i)+event.rawY-event.y)
                    }
                    touch.move(event.rawX,event.rawY)
                    if (touch.dragging) move(originX+touch.dx.roundToInt(),originY+touch.dy.roundToInt())
                    if (event.actionMasked==MotionEvent.ACTION_UP) {
                        view.isPressed=false
                        view.alpha=1f
                        val dragged=touch.dragging
                        if (touch.up()) view.performClick()
                        else if (dragged) view.postDelayed({
                            if (button===b) {
                                avoidStrip()
                                val pos=bounds.normalize(bounds.clamp(lp.x,lp.y))
                                positions[key]=pos
                            }
                        },32L)
                    }
                }
                MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_POINTER_UP -> {
                    touch.cancel()
                    view.isPressed=false
                    view.alpha=1f
                }
            }
            true
        }
        wm.addView(group,lp)
        window=group
        button=b
        refresh(false)
        recheck={ b.postDelayed({ avoidStrip() },32L) }
        // The status window is mounted immediately before W. Recheck once
        // its dimensions/coordinates have settled, without reflowing either.
        group.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> b.post { avoidStrip() } }
        b.post { avoidStrip() }
    }

    fun detach() {
        recheck=null
        val b=button ?: return
        button=null
        b.setOnClickListener(null)
        val root=window ?: b
        window=null
        runCatching { wm.removeViewImmediate(root) }
    }
}
