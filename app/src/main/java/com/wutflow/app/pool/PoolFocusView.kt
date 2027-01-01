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

/** A sibling of the draggable label. A cancel press takes effect on DOWN
 * and consumes its own UP even if the controller has already stopped. */
@SuppressLint("ViewConstructor","ClickableViewAccessibility")
internal class AssistButton(context:Context,private val active:()->Boolean,private val automatic:Boolean,click:()->Unit):View(context) {
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style=Paint.Style.STROKE
        strokeCap=Paint.Cap.ROUND
    }
    private var cancelling=false
    init {
        contentDescription=if (automatic) "WP เลือกลูก หาหลุมให้อัตโนมัติ" else "WP เลือกลูกและหลุมเอง"
        setOnClickListener { click() }
    }
    fun update(aim:PoolAssistAim) {
        contentDescription=when {
            aim.active -> "ยกเลิกการช่วยเล็ง"
            automatic -> "WP เลือกลูก หาหลุมให้อัตโนมัติ"
            else -> "WP เลือกลูกและหลุมเอง"
        }
        val tint=when {
            aim.active && !aim.acquiring && aim.bestPocket!=automatic -> 0xff858da0.toInt()
            aim.state==PoolAssistAim.State.READY -> 0xff70f2b1.toInt()
            aim.active -> measured
            else -> Color.WHITE
        }
        if (tint!=pen.color) {
            pen.color=tint
            invalidate()
        }
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if (event.actionMasked==MotionEvent.ACTION_DOWN) {
            cancelling=active()
            if (cancelling) performClick()
        }
        return cancelling || super.onTouchEvent(event)
    }
    override fun onDraw(canvas:Canvas) {
        val x=width*.5f
        val y=height*.5f
        val r=minOf(x,y)*.45f
        pen.strokeWidth=r*.21f
        if (automatic) {
            canvas.drawCircle(x,y,r*1.38f,pen)
            canvas.drawLine(x-r*.55f,y+r*.65f,x,y-r*.65f,pen)
            canvas.drawLine(x+r*.55f,y+r*.65f,x,y-r*.65f,pen)
            canvas.drawLine(x-r*.35f,y+r*.23f,x+r*.35f,y+r*.23f,pen)
            return
        }
        canvas.drawCircle(x,y,r,pen)
        canvas.drawPoint(x,y,pen)
        for (sign in listOf(-1,1)) {
            canvas.drawLine(x+sign*r*.65f,y,x+sign*r*1.4f,y,pen)
            canvas.drawLine(x,y+sign*r*.65f,x,y+sign*r*1.4f,pen)
        }
    }
}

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
        val board=focus.board
        val showPockets=board!=null && !board.contactOnly && board.lines.any { it.potted } &&
            frame.guide?.rolls.isNullOrEmpty()
        val margin=if (showPockets) .23f else 0f
        val unit=minOf(width/(2+2*margin),height/(1+2*margin))
        fun x(p:V)=((width-unit*2)/2+p.x*unit).toFloat()
        fun y(p:V)=((height-unit)/2+p.y*unit).toFloat()
        pen.color=OverlayPanelViews.LINE
        pen.strokeWidth=unit*.05f
        pen.style=Paint.Style.STROKE
        canvas.drawRect(maxOf(1f,(width-2*unit)/2),maxOf(1f,(height-unit)/2),
            minOf(width-1f,(width+2*unit)/2),minOf(height-1f,(height+unit)/2),pen)
        val width=maxOf(1.5f,unit*.07f)
        fun draw(points:List<V>,color:Int) {
            pen.color=color
            for (i in 1 until points.size) {
                val a=points[i-1]; val b=points[i]
                canvas.drawLine(x(a),y(a),x(b),y(b),pen)
            }
        }
        pen.strokeWidth=unit*.055f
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
            if (!board.contactOnly && !line.potted) canvas.drawCircle(x(end),y(end),unit*.046f,pen)
        }
        if (showPockets) {
            val marks=GuideInk.highlights(board,frame.detection.pockets) { line ->
                val fallback=if (line.index==board.target) GuideInk.PREDICTED else predicted
                val number=frame.guide?.numbers?.getOrNull(line.index) ?: frame.detection.balls.getOrNull(line.index)?.displayNumber
                if (line.cue) measured else if (frame.guide?.byBall==false) fallback else GuideInk.colour(number,fallback)
            }
            val radius=unit*.09f
            for ((well,inks) in marks) {
                val start=GuideInk.rimStart(well).toFloat()
                val sweep=GuideInk.RIM_SWEEP.toFloat()/inks.size
                for ((i,ink) in inks.withIndex()) pen.guideStroke(ink,width) {
                    canvas.drawArc(x(well)-radius,y(well)-radius,x(well)+radius,y(well)+radius,
                        start+i*sweep,sweep,false,pen)
                }
            }
            pen.strokeWidth=unit*.055f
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
    // A highlighted well can sit outside the playable cloth. Include the
    // rim in the photo, keeping all touch coordinates relative to the cloth.
    private val area=sample.guide?.let { GuideInk.bounds(it) } ?: table
    private val image=Bitmap.createBitmap(sample.pixels.rgb,area.t*sample.pixels.w+area.l,
        sample.pixels.w,area.w,area.h,Bitmap.Config.ARGB_8888)
    private val photo=RectF()
    private val rect=RectF()
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val painter=GuidePainter()
    private val density=resources.displayMetrics.density
    val grid by lazy { PoolFineGrid.from(sample.detection,sample.pixels.w,sample.pixels.h) }
    var showGrid=false
        set(value) { field=value; invalidate() }
    var showLines=true
        set(value) { field=value; invalidate() }
    var isolated:BallTrail?=null
        set(value) { field=value; invalidate() }
    var mark:V?=null
        set(value) { field=value; invalidate() }
    var pick:((V)->Unit)?=null
    init { contentDescription="ภาพโต๊ะที่พักไว้ ตรวจตำแหน่ง WP" }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        val scale=minOf(w.toFloat()/area.w,h.toFloat()/area.h)
        val dx=(w-area.w*scale)/2
        val dy=(h-area.h*scale)/2
        photo.set(dx,dy,w-dx,h-dy)
        rect.set(dx+(table.l-area.l)*scale,dy+(table.t-area.t)*scale,
            dx+(table.r-area.l)*scale,dy+(table.b-area.t)*scale)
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
        canvas.drawBitmap(image,null,photo,pen)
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
        if (showGrid) grid?.let {
            canvas.save()
            canvas.translate(rect.left,rect.top)
            canvas.scale(rect.width()/table.w,rect.height()/table.h)
            canvas.translate(-table.l.toFloat(),-table.t.toFloat())
            painter.drawGrid(canvas,it)
            canvas.restore()
        }
        fun paintGuide(guide:RouteDrawing) {
            canvas.save()
            canvas.clipRect(photo)
            canvas.translate(rect.left,rect.top)
            canvas.scale(rect.width()/table.w,rect.height()/table.h)
            canvas.translate(-table.l.toFloat(),-table.t.toFloat())
            painter.draw(canvas,guide)
            canvas.restore()
        }
        val single=isolated
        if (showLines && single!=null) {
            sample.guide?.isolate(single.slot)?.let(::paintGuide)
            ring(single.start,.038,if (sample.guide?.byBall==true) GuideInk.trailColour(single) else GuideInk.OBSERVED)
        } else if (showLines) {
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
                    if (focus.end!="POCKET") ring(focus.path.last(),cue.radius,color)
                    focus.target?.let { d.balls[it] }?.let { ring(it.center,it.radius*1.3,predicted) }
                    if (focus.end!="POCKET") focus.touch?.let { cross(it,predicted) }
                    d.ui.contact?.let { cross(it,measured) }
                }
            }
            sample.guide?.let(::paintGuide)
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
internal fun focusReview(context:Context,ui:OverlayPanelViews,frame:FocusFrame,share:Boolean,showPrediction:Boolean,showGrid:Boolean,
                         leave:()->Unit,resume:()->Unit,submit:(String,V?)->Unit):View {
    val content=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        setBackgroundColor(OverlayPanelViews.INSET)
    }
    val board=FocusTable(context,frame).apply { showLines=showPrediction }
    board.showGrid=showGrid && board.grid!=null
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
        text=if (frame.guide?.byBall==true && frame.guide.trails.isNotEmpty())
            "เส้นจริงแยกสี • เขียวสดคือลูกขาว • ประส้มคือช่วงขาด"
            else if (frame.guide?.byBall==true) "ฟ้า = ลูกขาว   สีตามลูก = ทางทาย"
            else "ฟ้า = ลูกขาว   ชมพู = เป้า   ทอง = ลูกอื่น   เขียวสด = ทางที่วัดได้"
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
    val paths=frame.guide?.trails.orEmpty().sortedByDescending { it.cue }
    fun normal() {
        toolbar.removeAllViews()
        board.mark=null
        board.pick=null
        hint.text=if (board.showGrid) "แตะเพื่อดูช่อง • นับจากซ้ายบน" else legend
        if (board.showGrid) board.pick={ p ->
            PoolFineGrid.cell(p)?.let { (x,y) ->
                board.mark=p
                hint.text="คอลัมน์ $x • แถว $y"
            }
        }
        button("กลับ",action=leave)
        if (board.grid!=null) button(fineGridLabel(board.showGrid)) {
            board.showGrid=!board.showGrid
            board.isolated=null
            normal()
        }
        if (showPrediction && paths.isNotEmpty()) {
            val current=board.isolated
            if (!board.showGrid) {
                if (current!=null) {
                    val kind=if (current.cue) "ลูกขาว" else "ลูกสี"
                    hint.text="$kind • เส้นที่ ${paths.indexOf(current)+1}/${paths.size} • แตะวงเพื่อดูทั้งหมด"
                } else hint.text="$legend • แตะจุดเริ่มเพื่อแยกเส้น"
                board.pick={ p ->
                    val nearest=paths.minByOrNull { (it.start-p).length() }
                    if (nearest!=null && (nearest.start-p).length()<=.06) {
                        board.isolated=nearest.takeUnless { it==board.isolated }
                        normal()
                    }
                }
            }
            button(when (current) {
                null -> "แยกเส้น"
                paths.last() -> "ดูทั้งหมด"
                else -> "ลูกถัดไป"
            }) {
                board.showGrid=false
                board.isolated=if (current==null) paths.first() else paths.getOrNull(paths.indexOf(current)+1)
                normal()
            }
        }
        if (share) button("ให้ข้อมูล") {
            board.isolated=null
            board.pick=null
            board.mark=null
            toolbar.removeAllViews()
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
