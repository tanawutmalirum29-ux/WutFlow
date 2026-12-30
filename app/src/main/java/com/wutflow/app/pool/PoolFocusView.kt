package com.wutflow.app.pool

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.wutflow.app.OverlayPanelViews

private val measured=0xff48f3ff.toInt()
private val predicted=0xffffc342.toInt()
private val marked=0xffff70bc.toInt()

/** Stays in the existing status strip. Never project graphics onto the
 * captured playing surface, including after the user drags the strip. */
@SuppressLint("ViewConstructor")
internal class FocusMini(context:Context):View(context) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
    private val loc=IntArray(2)
    private var sample:FocusFrame?=null
    private val expire=Runnable { sample=null; invalidate() }
    private val screen=DisplayMetrics().also {
        @Suppress("DEPRECATION")
        requireNotNull(context.getSystemService(WindowManager::class.java)).defaultDisplay.getRealMetrics(it)
    }
    fun update(frame:FocusFrame?) {
        removeCallbacks(expire)
        sample=frame?.takeIf { it.focus!=null }
        if (sample!=null) postDelayed(expire,450)
        invalidate()
    }
    override fun onDetachedFromWindow() {
        update(null)
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas:Canvas) {
        val frame=sample ?: return
        val focus=frame.focus ?: return
        getLocationOnScreen(loc)
        if ((loc[1]+height+2)*frame.pixels.h>=frame.detection.table.t*screen.heightPixels) return
        val unit=minOf(width/2f,height.toFloat())
        fun x(p:V)=((width-unit*2)/2+p.x*unit).toFloat()
        fun y(p:V)=((height-unit)/2+p.y*unit).toFloat()
        pen.color=OverlayPanelViews.LINE
        pen.strokeWidth=unit*.05f
        pen.style=Paint.Style.STROKE
        canvas.drawRect(1f,1f,width-1f,height-1f,pen)
        pen.strokeWidth=unit*.055f
        fun draw(points:List<V>,color:Int) {
            pen.color=color
            for (i in 1 until points.size) {
                val a=points[i-1]; val b=points[i]
                canvas.drawLine(x(a),y(a),x(b),y(b),pen)
            }
        }
        val board=focus.board
        if (board==null) {
            draw(focus.path,measured)
            draw(focus.cueTail,measured)
            focus.route?.let { draw(it.points,GuideInk.PREDICTED) }
        } else for (line in board.lines) {
            draw(line.points,when {
                line.cue -> measured
                line.index==board.target -> GuideInk.PREDICTED
                else -> predicted
            })
            val end=line.points.last()
            if (!board.contactOnly) canvas.drawCircle(x(end),y(end),unit*.046f,pen)
        }
        val target=focus.target?.let { frame.detection.balls[it] }
        if (target!=null) {
            pen.color=predicted
            canvas.drawCircle(x(target.center),y(target.center),unit*.09f,pen)
        }
        val start=focus.path.first()
        pen.style=Paint.Style.FILL
        pen.color=Color.WHITE
        canvas.drawCircle(x(start),y(start),unit*.082f,pen)
    }
}

/** Project a single frozen sample and its marks through one transform.
 * No pixels, touch events or corrected coordinates go back to the game. */
@SuppressLint("ViewConstructor")
internal class FocusTable(context:Context,val sample:FocusFrame):View(context) {
    private val table=sample.detection.table
    private val image=Bitmap.createBitmap(sample.pixels.rgb,table.t*sample.pixels.w+table.l,
        sample.pixels.w,table.w,table.h,Bitmap.Config.ARGB_8888)
    private val rect=RectF()
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val density=resources.displayMetrics.density
    var showLines=true
        set(value) { field=value; invalidate() }
    var mark:V?=null
        set(value) { field=value; invalidate() }
    var pick:((V)->Unit)?=null
    init { contentDescription="ภาพโต๊ะที่พักไว้ ตรวจตำแหน่ง WP" }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        val scale=minOf(w.toFloat()/table.w,h.toFloat()/table.h)
        val dx=(w-table.w*scale)/2
        val dy=(h-table.h*scale)/2
        rect.set(dx,dy,w-dx,h-dy)
    }
    fun tablePoint(x:Float,y:Float):V? {
        if (!rect.contains(x,y)) return null
        return V(2.0*(x-rect.left)/rect.width(),(y-rect.top).toDouble()/rect.height())
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if (pick==null) return false
        if (event.actionMasked==MotionEvent.ACTION_UP) {
            tablePoint(event.x,event.y)?.let { pick?.invoke(it) }
            performClick()
        }
        return true
    }
    override fun performClick():Boolean { super.performClick(); return true }

    override fun onDraw(canvas:Canvas) {
        if (rect.isEmpty) return
        canvas.drawBitmap(image,null,rect,pen)
        val d=sample.detection
        val focus=sample.focus
        fun x(p:V)=rect.left+(p.x*rect.width()/2).toFloat()
        fun y(p:V)=rect.top+(p.y*rect.height()).toFloat()
        val u=maxOf(1f,minOf(density,rect.height()/155f))
        pen.style=Paint.Style.STROKE
        pen.strokeCap=Paint.Cap.ROUND
        fun stroke(color:Int,draw:()->Unit) {
            pen.color=0xd9191933.toInt()
            pen.strokeWidth=3.8f*u
            draw()
            pen.color=color
            pen.strokeWidth=1.8f*u
            draw()
        }
        fun ring(center:V,r:Double,color:Int) {
            stroke(color) { canvas.drawCircle(x(center),y(center),r.toFloat()*rect.height(),pen) }
        }
        fun cross(p:V,color:Int) {
            val a=x(p); val b=y(p)
            stroke(color) {
                canvas.drawLine(a-5*u,b,a+5*u,b,pen)
                canvas.drawLine(a,b-5*u,a,b+5*u,pen)
            }
        }
        if (showLines) {
            val cue=d.balls.singleOrNull { it.number==0 }
            if (cue!=null) {
                ring(cue.center,cue.radius*1.26,measured)
                if (focus!=null) {
                    val line=Path()
                    for ((i,p) in focus.path.withIndex()) {
                        if (i==0) line.moveTo(x(p),y(p)) else line.lineTo(x(p),y(p))
                    }
                    val color=if (focus.basis=="PLAN") predicted else measured
                    pen.pathEffect=DashPathEffect(floatArrayOf(6*u,5*u),0f)
                    stroke(color) { canvas.drawPath(line,pen) }
                    pen.pathEffect=null
                    ring(focus.path.last(),cue.radius,color)
                    focus.target?.let { d.balls[it] }?.let { ring(it.center,it.radius*1.3,predicted) }
                    val guide=sample.guide
                    if (guide!=null) {
                        val dash=if (guide.board==null) DashPathEffect(floatArrayOf(6*u,5*u),0f) else null
                        GuideInk.segments(guide) { a,b,ink ->
                            pen.pathEffect=if (ink==GuideInk.OBSERVED) null else dash
                            pen.color=ink
                            pen.strokeWidth=1.8f*u
                            val p=table.point(a.x,a.y)
                            val q=table.point(b.x,b.y)
                            canvas.drawLine(x(p),y(p),x(q),y(q),pen)
                        }
                        pen.pathEffect=null
                    }
                    focus.touch?.let { cross(it,predicted) }
                    d.ui.contact?.let { cross(it,measured) }
                }
            }
        }
        mark?.let { cross(it,marked); ring(it,.045,marked) }
    }
}

private fun FocusFrame.description():String {
    val f=focus ?: return "ภาพพัก #$index • ยังยืนยันลูกขาวหรือแนวไม่ได้"
    val plan=f.board
    val source=if (plan?.previewPct!=null) {
        val basis=if (plan.fromHistory) "ประวัติแรง" else "โมเดล"
        "ทายตามเป้า ${plan.previewPct}% • $basis"
    } else when(f.basis) {
        "PLAN" -> "ทอง • คำทายฟิสิกส์"
        "CUE" -> "ฟ้า • แนวไม้เท่านั้น"
        else -> "ฟ้า • แนวเล็งเท่านั้น"
    }
    val result=when(f.end) {
        "BALL" -> "ลูกเป้าที่กำลังเล็ง"
        "LIMIT" -> "ถึงขอบถ้าแรงพอ"
        "POCKET" -> "เข้าหลุม"
        "CUSHION" -> "กระทบขอบ"
        "STOP" -> "หยุด"
        else -> "เป้าหมายไม่ชัด"
    }
    return "ภาพพัก #$index • $source • $result"+if (!detection.ready) " • อ่านบางส่วน" else ""
}

/** Full-size review is mounted only in the expanded, paused WP window. */
internal fun focusReview(context:Context,ui:OverlayPanelViews,frame:FocusFrame,share:Boolean,
                         leave:()->Unit,resume:()->Unit,submit:(String,V?)->Unit):View {
    val content=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        setBackgroundColor(OverlayPanelViews.INSET)
    }
    val board=FocusTable(context,frame)
    val status=TextView(context).apply {
        gravity=Gravity.CENTER
        textSize=13f
        setTextColor(Color.WHITE)
        text=frame.description()
    }
    val hint=TextView(context).apply {
        gravity=Gravity.CENTER
        textSize=12f
        setTextColor(OverlayPanelViews.GOLD)
        text="ฟ้า = ขาว   ชมพู = เป้า   ทอง = ลูกอื่น   เขียว = ที่วัดได้"
    }
    val toolbar=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL }
    content.addView(status)
    content.addView(board,LinearLayout.LayoutParams(-1,0,1f))
    content.addView(hint)
    content.addView(toolbar)
    fun button(text:String,accent:Boolean=false,action:()->Unit) {
        val color=if (accent) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE
        toolbar.addView(ui.button(text,color,action),LinearLayout.LayoutParams(0,-2,1f))
    }
    val legend=hint.text
    fun normal() {
        toolbar.removeAllViews()
        board.mark=null
        board.pick=null
        hint.text=legend
        button("กลับ",action=leave)
        button(if (board.showLines) "ซ่อนเส้น" else "แสดงเส้น") {
            board.showLines=!board.showLines
            normal()
        }
        if (share) button("ให้ข้อมูล") {
            toolbar.removeAllViews()
            board.showLines=true
            hint.text="เลือกสิ่งที่จะตรวจ • เมื่อยืนยันจะส่งกับคลิปชิ้นถัดไป"
            button("ยกเลิก") { normal() }
            fun choose(kind:String,prompt:String) {
                toolbar.removeAllViews()
                hint.text=prompt
                button("ยกเลิก") { normal() }
                button("ยืนยันและอ่านต่อ",true) {
                    if (kind=="MATCH" || board.mark!=null) submit(kind,board.mark)
                    else hint.text="แตะตำแหน่งในภาพก่อนยืนยัน"
                }
                if (kind!="MATCH") board.pick={ p ->
                    board.mark=p
                    hint.text="กากบาทชมพู = จุดที่เลือก • แตะใหม่เพื่อแก้"
                }
            }
            if (frame.focus!=null) button("ตรงแล้ว") { choose("MATCH","ยืนยันว่า WP จับลูกและจุดได้ตรง") }
            button("ลูกขาว") { choose("CUE","แตะศูนย์กลางลูกขาวจริง") }
            button("ลูกเป้า") { choose("TARGET","แตะศูนย์กลางลูกที่ตั้งใจให้ดู") }
            button("จุดชน") { choose("POINT","แตะจุดที่ผิวลูกสัมผัสกัน") }
        }
        button("อ่านต่อ",true,resume)
    }
    normal()
    return content
}
