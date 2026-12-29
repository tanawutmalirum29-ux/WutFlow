package com.wutflow.app

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

/** Independent, user-enabled, local-only performance surface. The game is
 * never estimated from system RAM. Android 10+ limits PSS to caller UID. */
internal class PerformanceHud(
    private val context:Context,
    private val manager:WindowManager,
    private val preferences:SharedPreferences,
    private val main:Handler,
    private val thai:()->Boolean,
    private val disable:()->Unit
) {
    private val worker=Executors.newSingleThreadExecutor()
    private val activity=context.getSystemService(ActivityManager::class.java)
    private var root:LinearLayout?=null
    private var body:TextView?=null
    private var params:WindowManager.LayoutParams?=null
    private var bounds:OverlayBounds?=null
    private var hidden=false
    private var busy=false
    private var closed=false
    private var generation=0
    private var cpuAt=0L
    private var wallAt=0L
    private var frameAt=0
    private var frameTime=0L
    private var frameOwner:HarvestRequest?=null
    private var lastRefresh=0L

    private fun dp(n:Int)=(n*context.resources.displayMetrics.density+.5f).toInt().coerceAtLeast(1)
    private fun tr(th:String,en:String)=if(thai())th else en
    private fun position(key:String)=OverlayPosition(
        preferences.getFloat("performance_${key}_x",1f),
        preferences.getFloat("performance_${key}_y",0f)).safe()
    private fun save(b:OverlayBounds,p:OverlayPosition){
        preferences.edit().putFloat("performance_${b.orientationKey}_x",p.x)
            .putFloat("performance_${b.orientationKey}_y",p.y).apply()
    }
    private fun mem(mib:Long):String =
        if(mib>=1024)String.format(Locale.US,"%.1f GB",mib/1024.0) else "${mib} MB"

    @SuppressLint("RtlHardcoded")
    fun show(w:Int,h:Int){
        if(closed || w<=0 || h<=0)return
        val viewWidth=min(w,dp(186))
        val scale=context.resources.configuration.fontScale.coerceIn(.85f,1.35f)
        val viewHeight=min(h,dp((121*scale).toInt()))
        val b=OverlayBounds(w,h,viewWidth,viewHeight)
        if(root!=null && bounds?.screenWidth==w && bounds?.screenHeight==h &&
            bounds?.windowWidth==viewWidth && bounds?.windowHeight==viewHeight){restore();return}
        detach()
        val ui=OverlayPanelViews(context,thai)
        val head=TextView(context).apply{
            text=tr("ประสิทธิภาพ  ⠿","Performance  ⠿")
            textSize=12f;setTextColor(OverlayPanelViews.ACCENT)
            contentDescription=tr("หน้าต่างประสิทธิภาพ ลากเพื่อย้าย","Performance HUD drag to move")
            gravity=Gravity.CENTER_VERTICAL;setPadding(dp(5),0,0,0)
            isClickable=true
        }
        val close=TextView(context).apply{
            text="×";textSize=18f;gravity=Gravity.CENTER;setTextColor(Color.WHITE)
            contentDescription=tr("ปิดหน้าต่างประสิทธิภาพ","Close performance HUD")
            setOnClickListener{disable()}
        }
        val row=LinearLayout(context).apply{
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            addView(head,LinearLayout.LayoutParams(0,dp(25),1f))
            addView(close,LinearLayout.LayoutParams(dp(32),dp(28)))
        }
        val reading=TextView(context).apply{
            text=tr("กำลังวัด…","Measuring…");textSize=11f;setTextColor(Color.WHITE)
            includeFontPadding=false;setLineSpacing(dp(2).toFloat(),1f)
            setPadding(dp(5),0,dp(5),dp(4))
        }
        val window=LinearLayout(context).apply{
            orientation=LinearLayout.VERTICAL
            background=ui.shape(0xE6222540.toInt(),10,OverlayPanelViews.LINE)
            setPadding(dp(3),dp(1),dp(3),dp(2))
            addView(row,LinearLayout.LayoutParams(-1,-2))
            addView(reading,LinearLayout.LayoutParams(-1,0,1f))
        }
        val p=b.project(position(b.orientationKey))
        val layout=WindowManager.LayoutParams(viewWidth,viewHeight,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply{
            title="WutFlow Performance";gravity=Gravity.TOP or Gravity.LEFT;x=p.x;y=p.y
        }
        try{
            manager.addView(window,layout)
            root=window;body=reading;params=layout;bounds=b
            cpuAt=Process.getElapsedCpuTime();wallAt=SystemClock.elapsedRealtime()
            frameTime=wallAt;frameAt=0;frameOwner=null;lastRefresh=0
            drag(head);drag(reading)
        }catch(_:RuntimeException){detach()}
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun drag(handle:View){
        val slop=ViewConfiguration.get(context).scaledTouchSlop
        var downX=0f;var downY=0f;var ox=0;var oy=0;var moved=false
        handle.setOnTouchListener{v,event->
            val p=params?:return@setOnTouchListener false
            val b=bounds?:return@setOnTouchListener false
            when(event.actionMasked){
                MotionEvent.ACTION_DOWN->{downX=event.rawX;downY=event.rawY;ox=p.x;oy=p.y;moved=false;true}
                MotionEvent.ACTION_MOVE,MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    if(event.actionMasked!=MotionEvent.ACTION_CANCEL){
                        val dx=event.rawX-downX;val dy=event.rawY-downY
                        if(abs(dx)>slop || abs(dy)>slop)moved=true
                        if(moved){
                            val q=b.clamp(ox+dx.toInt(),oy+dy.toInt());p.x=q.x;p.y=q.y
                            root?.let{runCatching{manager.updateViewLayout(it,p)}}
                        }
                    }
                    if(event.actionMasked!=MotionEvent.ACTION_MOVE && moved)
                        save(b,b.normalize(OverlayPoint(p.x,p.y),position(b.orientationKey)))
                    if(event.actionMasked==MotionEvent.ACTION_UP && !moved)v.performClick()
                    true
                }
                else->true
            }
        }
    }

    // A hidden HUD contributes neither pixels nor touches to a capture/gesture.
    // Keep its WindowManager identity and position; restore after the frame.
    fun suspend():Boolean {
        val v=root?:return false;val p=params?:return false
        if(hidden)return false
        hidden=true;v.visibility=View.INVISIBLE
        p.flags=p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching{manager.updateViewLayout(v,p)}
        return true
    }
    fun suspendForGesture(points:List<OverlayPoint>):Boolean {
        val v=root?:return false
        if(hidden || !v.isAttachedToWindow)return false
        val at=IntArray(2);v.getLocationOnScreen(at)
        val r=android.graphics.Rect(at[0],at[1],at[0]+v.width,at[1]+v.height)
        val touches=points.any{r.contains(it.x,it.y)} || points.zipWithNext().any{(a,b)->
            android.graphics.Rect.intersects(r,android.graphics.Rect(minOf(a.x,b.x),minOf(a.y,b.y),
                maxOf(a.x,b.x)+1,maxOf(a.y,b.y)+1))
        }
        return touches && suspend()
    }
    fun restore(){
        val v=root?:return;val p=params?:return
        if(!hidden)return
        hidden=false
        p.flags=p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        v.visibility=View.VISIBLE
        runCatching{manager.updateViewLayout(v,p)}
    }
    fun detach(){
        generation++;hidden=false
        root?.let{runCatching{manager.removeViewImmediate(it)}}
        root=null;body=null;params=null;bounds=null
    }
    fun close(){
        if(closed)return
        closed=true;detach();worker.shutdownNow()
    }

    private fun gamePssMiB():Long? {
        if(Build.VERSION.SDK_INT>=29)return null
        val am=activity?:return null
        return runCatching{
            @Suppress("DEPRECATION")
            val pids=am.runningAppProcesses.orEmpty().filter{
                it.uid!=Process.myUid() && it.pkgList?.contains(HarvestAccess.GAME)==true
            }.map{it.pid}.distinct().toIntArray()
            if(pids.isEmpty())return@runCatching null
            // On eligible older versions a zero is unavailable, not zero RAM.
            val reports=am.getProcessMemoryInfo(pids)
            val values=reports.map{it.totalPss.toLong()}
            if(values.size!=pids.size || values.any{it<=0})null else (values.sum()/1024).coerceAtLeast(1)
        }.getOrNull()
    }

    fun refresh(request:HarvestRequest?){
        if(root==null || closed || busy)return
        val now=SystemClock.elapsedRealtime()
        if(now-lastRefresh<2000)return
        lastRefresh=now
        val cpu=Process.getElapsedCpuTime();val elapsed=now-wallAt
        val usage=if(elapsed>=500)((cpu-cpuAt).coerceAtLeast(0)*100L/elapsed) else null
        cpuAt=cpu;wallAt=now
        val frames=request?.scanFrames?:0
        val fps=if(request!=null && request===frameOwner && now-frameTime>=500)
            (frames-frameAt).coerceAtLeast(0)*1000.0/(now-frameTime) else null
        frameAt=frames;frameTime=now;frameOwner=request
        val active=request!=null
        val count=if(request?.mode==HarvestMode.SCAN)request.scanCount else null
        val token=generation
        busy=true
        worker.execute{
            val pss=runCatching{Debug.getPss()/1024}.getOrNull()?.takeIf{it>0}
            val ram=runCatching{ActivityManager.MemoryInfo().also{requireNotNull(activity).getMemoryInfo(it)}}.getOrNull()
            val total=ram?.totalMem?.div(1024*1024)?.takeIf{it>0}
            val avail=ram?.availMem?.div(1024*1024)?.takeIf{it>=0}
            val game=gamePssMiB()
            main.post{
                busy=false
                if(closed || generation!=token || body==null)return@post
                val cpuText=usage?.let{"$it%"}?:"–"
                val ramText=pss?.let{"$it MB"}?:"–"
                val system=if(total!=null && avail!=null && avail<=total)
                    tr("RAM เครื่อง","Device RAM")+": "+mem(total-avail)+" / "+mem(total)
                    else tr("RAM เครื่อง: ไม่ทราบ","Device RAM: unavailable")
                val free=if(avail!=null && total!=null && avail<=total)
                    tr("เหลือ ","Available ")+mem(avail)+if(ram?.lowMemory==true)tr(" • ต่ำ"," • low")else ""
                    else tr("RAM เหลือ: ไม่ทราบ","Available: unknown")
                val gameText=if(game!=null)tr("RAM เกม: ","Game RAM: ")+mem(game)
                    else tr("RAM เกม: อ่านไม่ได้","Game RAM: unavailable")
                val scan=if(active){
                    val rate=fps?.let{String.format(Locale.US,"%.1f",it)}?:"–"
                    "AI: "+rate+tr(" ภาพ/วิ"," fps")+(count?.let{tr(" • $it จุด"," • $it hits")}?: "")
                }else tr("AI: ไม่ได้สแกน","AI: idle")
                body?.text="W: CPU $cpuText"+tr("/คอร์","/core")+" • RAM $ramText\n"+system+"\n"+free+"\n"+gameText+"\n"+scan
            }
        }
    }
}
