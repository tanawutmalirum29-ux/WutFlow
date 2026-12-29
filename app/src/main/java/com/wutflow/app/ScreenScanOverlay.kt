package com.wutflow.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.hypot

internal data class WheatGuide(
    val status:String,
    val search:WheatSearch.Reading?=null,
    val path:List<OverlayPoint> = emptyList(),
    val showStatus:Boolean = true
)

/** Non-interactive, transient annotations. No click-through coordinates are exported. */
@SuppressLint("ViewConstructor", "RtlHardcoded")
internal class ScreenScanOverlay(context: Context,private val manager: WindowManager,private val thai: Boolean): View(context) {
    private val layout=WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT).apply {
        gravity=Gravity.TOP or Gravity.LEFT
        alpha=.55f
        title="WutFlow read-only screen scan"
    }
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
    private val at=IntArray(2)
    private var hits=emptyList<ScanMatch>()
    private var guide:WheatGuide?=null
    private var fw=1;private var fh=1;private var dw=1;private var dh=1
    fun update(matches: List<ScanMatch>,frameWidth: Int,frameHeight: Int,displayWidth: Int,displayHeight: Int) {
        guide=null
        hits=matches;fw=frameWidth;fh=frameHeight;dw=displayWidth;dh=displayHeight
        if(hits.isNotEmpty() && parent==null) manager.addView(this,layout)
        if(hits.isEmpty()) hide()
        invalidate()
    }
    fun showWheat(value:WheatGuide,frameWidth:Int,frameHeight:Int,displayWidth:Int,displayHeight:Int) {
        guide=value
        fw=frameWidth;fh=frameHeight;dw=displayWidth;dh=displayHeight
        if(parent==null){
            layout.title="WutFlow wheat guide"
            layout.alpha=.72f
            manager.addView(this,layout)
        }
        visibility=VISIBLE
        invalidate()
    }

    // Let the compositor remove our pixels before creating the next ImageReader.
    // Keep the stop button in its own window throughout the session.
    fun beforeWheatCapture():Boolean {
        if(parent==null || guide==null || visibility!=VISIBLE)return false
        visibility=INVISIBLE
        return true
    }

    fun hide() { if(parent!=null) runCatching { manager.removeViewImmediate(this) } }
    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(at)
        canvas.save();canvas.translate(-at[0].toFloat(),-at[1].toFloat())
        val sx=dw.toFloat()/fw;val sy=dh.toFloat()/fh
        val size=resources.displayMetrics.scaledDensity
        guide?.let {
            drawGuide(canvas,it,sx,sy,size)
            canvas.restore()
            return
        }
        for(m in hits) {
            val b=m.box
            val l=b.x*sx;val t=b.y*sy;val r=b.right*sx;val bot=b.bottom*sy
            pen.style=Paint.Style.STROKE;pen.strokeWidth=2.5f*size;pen.color=Color.rgb(30, 255, 124)
            canvas.drawRect(l,t,r,bot,pen)
            pen.style=Paint.Style.FILL;pen.textSize=13*size
            val title=m.title(thai)+if(m.label.category=="crop" && m.label.state=="ripe")
                if(thai) " • โตเต็มที่" else " • ripe" else ""
            val textY=(t-4*size).coerceAtLeast(15*size)
            pen.color=Color.rgb(8,45,28)
            canvas.drawRect(l,textY-14*size,minOf(dw.toFloat(),l+pen.measureText(title)+8*size),textY+3*size,pen)
            pen.color=Color.WHITE
            canvas.drawText(title,l+4*size,textY,pen)
        }
        canvas.restore()
    }

    private fun drawGuide(c:Canvas,g:WheatGuide,sx:Float,sy:Float,d:Float) {
        val ink=Color.rgb(10,19,42)
        val cyan=Color.rgb(64,233,255)
        val gold=Color.rgb(255,202,66)
        val mint=Color.rgb(68,255,146)
        val left=at[0].toFloat();val top=at[1].toFloat()
        val right=left+width
        fun label(text:String,x:Float,y:Float,color:Int,center:Boolean=false){
            pen.style=Paint.Style.FILL
            pen.textSize=(if(center)14 else 12)*d
            pen.isFakeBoldText=true
            val available=width-22*d
            val measured=pen.measureText(text)
            if(measured>available && available>0)pen.textSize*=available/measured
            val w=pen.measureText(text)+12*d
            val l=(if(center)x-w/2 else x).coerceIn(left,maxOf(left,right-w))
            val t=(y-22*d).coerceIn(top,maxOf(top,top+height-23*d))
            pen.color=ink
            c.drawRoundRect(l,t,l+w,t+22*d,5*d,5*d,pen)
            pen.color=color
            c.drawText(text,l+6*d,t+11*d-(pen.ascent()+pen.descent())/2,pen)
            pen.isFakeBoldText=false
        }
        fun frame(box:ScanBox,color:Int,focus:Boolean=false) {
            pen.style=Paint.Style.STROKE
            val w=if(focus)3*d else 1.7f*d
            for(pass in 0..1){
                pen.color=if(pass==0)ink else color
                pen.strokeWidth=if(pass==0)w+1.5f*d else w
                c.drawRoundRect(box.x*sx,box.y*sy,box.right*sx,box.bottom*sy,5*d,5*d,pen)
            }
        }
        // Brackets delineate the actual field-search region even before a hit.
        pen.style=Paint.Style.STROKE;pen.strokeWidth=2*d;pen.color=cyan
        for(x in listOf(.08f,.92f))for(y in listOf(.09f,.90f)){
            val a=x*dw;val b=y*dh
            c.drawLine(a,b,a+(if(x<.5f)16 else -16)*d,b,pen)
            c.drawLine(a,b,a,b+(if(y<.5f)16 else -16)*d,pen)
        }
        val search=g.search
        if(search!=null){
            for(hit in search.landmarks.take(6)){
                frame(hit.box,cyan)
                label(hit.title(thai),hit.box.x*sx,hit.box.y*sy-2*d,cyan)
            }
            search.projected?.let { b ->
                val violet=Color.rgb(220,170,255)
                pen.pathEffect=DashPathEffect(floatArrayOf(8*d,5*d),0f)
                frame(b,violet)
                pen.pathEffect=null
                label(if(thai)"ตำแหน่งตามผัง • รอยืนยัน" else "Mapped location • unverified",b.x*sx,b.y*sy-2*d,violet)
            }
            for(bed in search.beds.sortedBy{it===search.selected}){
                val focused=bed===search.selected
                val color=if(focused)mint else gold
                val b=bed.box
                frame(b,color,focused)
                if(focused)for((i,p) in bed.field.points.withIndex()){
                    pen.style=Paint.Style.FILL;pen.color=ink
                    c.drawCircle(p.x*sx,p.y*sy,4*d,pen)
                    pen.color=when(bed.tiles[i]){
                        WheatTile.EMPTY->Color.rgb(245,159,103)
                        WheatTile.SHOOT->mint
                        WheatTile.GREEN->Color.rgb(168,229,46)
                        WheatTile.RIPE->gold
                        WheatTile.UNKNOWN->Color.LTGRAY
                    }
                    c.drawCircle(p.x*sx,p.y*sy,2.8f*d,pen)
                }
                label(bed.summary(thai),b.x*sx,b.y*sy-2*d,color)
            }
        }
        val zoom = (search?.step as? WheatMapNavigator.Step.Zoom)?.pinch
        val routes = if (zoom == null) listOf(g.path) else listOf(zoom.first,zoom.second)
        for (route in routes) if(route.isNotEmpty()){
            pen.strokeCap=Paint.Cap.ROUND
            for(pass in 0..1){
                pen.style=Paint.Style.STROKE;pen.color=if(pass==0)ink else gold
                pen.strokeWidth=(if(pass==0)6 else 3)*d
                c.drawCircle(route.first().x*sx,route.first().y*sy,6*d,pen)
                route.zipWithNext().forEach{(a,b)->c.drawLine(a.x*sx,a.y*sy,b.x*sx,b.y*sy,pen)}
                if(route.size==2){
                    val x=route.last().x*sx;val y=route.last().y*sy
                    val dx=x-route.first().x*sx;val dy=y-route.first().y*sy
                    val s=12*d/hypot(dx,dy).coerceAtLeast(1f)
                    for(side in listOf(-.55f,.55f))c.drawLine(x,y,x-s*(dx+side*dy),y-s*(dy-side*dx),pen)
                }
            }
            pen.strokeCap=Paint.Cap.BUTT
        }
        if(g.showStatus)label(g.status,left+width*.5f,top+27*d,Color.WHITE,center=true)
    }
}
