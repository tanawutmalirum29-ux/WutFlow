package com.wutflow.app.pool

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.wutflow.app.pool.bridge.*
import org.json.JSONObject

/** Only freshly captured offline practice geometry can become a touch.
 * Browser frame identifiers select an observed board, never screen pixels. */
internal data class RemotePracticeFrame(val id:String,val detection:Detection,val screen:LabScreen,
    val at:Long,val editor:Boolean,val aim:Boolean,val patch:AimPatch) {
    val balls get()=detection.balls.filterNot{it.remembered}
    fun agrees(other:RemotePracticeFrame):Boolean =
        detection.table==other.detection.table && screen==other.screen && editor==other.editor &&
            balls.size==other.balls.size && balls.all { b ->
                other.balls.count { it.number==b.number && (it.center-b.center).length()<=.012 }==1
            }
}

/** A ball may be lifted above a finger while the editor drag is held.
 * Measure that displacement on a settled frame instead of assuming a
 * device-specific pixel offset. The first move and at most two improving
 * corrections use fresh geometry; an unchanged/ambiguous result stops. */
internal object PracticePlacement {
    const val MAX_ATTEMPTS=3
    const val TOLERANCE=.018
    private const val MIN_PROGRESS=.006
    fun safe(point:V,selected:Reading,balls:List<Reading>,pockets:List<V>):Boolean =
        minOf(point.x,2-point.x,point.y,1-point.y)>=selected.radius &&
        balls.none{it!==selected&&(it.center-point).length()<it.radius+selected.radius+.006} &&
        pockets.none{(it-point).length()<selected.radius*2}
    fun sameOtherBalls(before:List<Reading>,after:List<Reading>,selected:Int?):Boolean {
        val a=before.filter{it.number!=selected}
        val b=after.filter{it.number!=selected}
        return a.size==b.size && a.all{old->b.count{it.number==old.number&&(it.center-old.center).length()<=.012}==1}
    }
    fun correction(goal:V,previousFinger:V,before:V,actual:V):V? {
        val prior=(before-goal).length()
        val error=(actual-goal).length()
        val offset=previousFinger-actual
        if(prior-error<MIN_PROGRESS || (actual-before).length()<MIN_PROGRESS || offset.length()>.30)return null
        return goal+offset
    }
}

/** One bounded task, actual camera confirmation rather than gesture ACK. */
internal class PoolRemotePractice(private val owner:()->PoolObserver?,private val power:(Int)->Boolean={false}) {
    private val main=Handler(Looper.getMainLooper())
    private data class Shape(val id:String,val detection:Detection,val screen:LabScreen,val at:Long,val editor:Boolean)
    private val exposed=LinkedHashMap<String,Shape>()
    private data class Op(val request:String,val session:String,val generation:Long,val expires:Long,val frame:String,
        val index:Int?,val target:V?,val angle:Double?,val engine:PoolAutoAim=PoolAutoAim(),
        var source:Reading?=null,var started:Long=0,var delivered:Long=0,var dispatching:Boolean=false,var attempts:Int=0,
        var confirmedFrames:Int=0,var lastFrame:String?=null,var anchor:Detection?=null,
        var finger:V?=null,var beforeDrag:V?=null,var observed:V?=null,var stableFrames:Int=0,val powerPct:Int?=null)
    private data class Result(val session:String,val json:JSONObject)
    private var pending:Op?=null
    private val results=LinkedHashMap<String,Result>()
    private fun now()=SystemClock.elapsedRealtime()
    @Synchronized fun expose(f:RemotePracticeFrame?,json:JSONObject):JSONObject {
        if(f!=null&&f.id==json.optString("frameId")) {
            exposed[f.id]=Shape(f.id,f.detection,f.screen,f.at,f.editor)
            while(exposed.size>16)exposed.remove(exposed.keys.first())
        }
        return json.put("practiceReady",f?.editor==true && f.id==json.optString("frameId"))
            .put("editorOpen",f?.editor==true && f.id==json.optString("frameId"))
            .put("aimReady",f?.aim==true && f.id==json.optString("frameId"))
            .put("aimDeg",f?.takeIf{it.id==json.optString("frameId")}?.detection?.ui?.aimAngle ?: json.opt("aimDeg") ?: JSONObject.NULL)
    }
    @Synchronized fun command(c:WpCommand,rev:Long):WpReply {
        if(c.action=="getPracticeAction"){
            require(c.args.keys().asSequence().toSet()==setOf("operationId"))
            val id=c.args.get("operationId") as? String ?: throw IllegalArgumentException()
            val result=results[id]?.takeIf{it.session==c.session}?.json ?: return WpReply("NOT_READY",rev)
            return WpReply(revision=rev,data=JSONObject(result.toString()))
        }
        if(c.action !in setOf("movePracticeBall","aimPracticeCue","setPracticePower"))return WpReply("UNSUPPORTED",rev)
        if(pending!=null)return WpReply("BUSY",rev)
        if(c.action=="setPracticePower"){
            require(c.args.keys().asSequence().toSet()==setOf("powerPct"))
            val pct=c.args.get("powerPct") as? Int ?: throw IllegalArgumentException("powerPct")
            require(pct in WP_QUICK_POWER_LEVELS)
            val grant=WpBridgeRuntime.bridge.current() ?: return WpReply("NOT_AUTHORIZED",rev)
            if(grant.session!=c.session||!WpBridgeRuntime.isPairedGrant(grant))return WpReply("NOT_AUTHORIZED",rev)
            val op=Op(c.request,c.session,grant.generation,c.expires,"",null,null,null,powerPct=pct)
            pending=op
            val result=write(op,"PENDING")
            main.post{tick(op)}
            return WpReply(revision=rev,data=result)
        }
        val move=c.action=="movePracticeBall"
        require(c.args.keys().asSequence().toSet()==if(move)setOf("frameId","ballIndex","x","y")else setOf("frameId","angleDeg"))
        val frame=c.args.get("frameId") as? String ?: throw IllegalArgumentException()
        val shape=exposed[frame] ?: return WpReply("STALE_FRAME",rev)
        if(now()-shape.at !in 0..3000)return WpReply("STALE_FRAME",rev)
        fun num(k:String):Double=(c.args.get(k) as? Number)?.toDouble()?.takeIf{it.isFinite()} ?: throw IllegalArgumentException(k)
        val i=if(move) (c.args.get("ballIndex") as? Int ?: throw IllegalArgumentException()) else null
        val goal=if(move)V(num("x").also{require(it in 0.0..2.0)},num("y").also{require(it in 0.0..1.0)}) else null
        val angle=if(move)null else num("angleDeg").also{require(it in 0.0..360.0)}%360
        if(move&&!shape.editor)return WpReply("NOT_READY",rev)
        if(i!=null)require(i in shape.detection.balls.filterNot{it.remembered}.indices)
        val grant=WpBridgeRuntime.bridge.current() ?: return WpReply("NOT_AUTHORIZED",rev)
        if(grant.session!=c.session || !WpBridgeRuntime.isPairedGrant(grant))return WpReply("NOT_AUTHORIZED",rev)
        val op=Op(c.request,c.session,grant.generation,c.expires,frame,i,goal,angle)
        pending=op
        val result=write(op,"PENDING")
        main.post{tick(op)}
        return WpReply(revision=rev,data=result)
    }
    @Synchronized private fun write(op:Op,phase:String,reason:String?=null,f:RemotePracticeFrame?=null,actual:JSONObject?=null):JSONObject {
        val result=JSONObject().put("operationId",op.request).put("phase",phase)
        reason?.let{result.put("reason",it)};f?.let{result.put("frameId",it.id)};actual?.let{result.put("actual",it)}
        results[op.request]=Result(op.session,result)
        while(results.size>32)results.remove(results.keys.first())
        if(phase!="PENDING"&&pending===op)pending=null
        return result
    }
    @Synchronized private fun active(op:Op)=pending===op
    private fun authorized(op:Op):Boolean {
        if(!active(op)||System.currentTimeMillis()>=op.expires)return false
        val g=WpBridgeRuntime.bridge.current() ?: return false
        return g.generation==op.generation&&g.session==op.session
    }
    @Synchronized fun stop(session:String) {
        pending?.takeIf{it.session==session}?.let{write(it,"FAILED","SESSION_INTERRUPTED")}
        exposed.clear()
    }
    private fun tick(op:Op) {
        if(!active(op))return
        if(!authorized(op)){write(op,"FAILED","SESSION_INTERRUPTED");return}
        val o=owner()
        if(o==null || o.lab!=null || o.drill!=null || o.boardSurvey || o.practice.shotInProgress()){
            write(op,"FAILED","NOT_READY");return
        }
        val f=o.remotePracticeFrame
        val started=if(op.started==0L)now().also{op.started=it}else op.started
        if(now()-started>12_000){write(op,"FAILED","OBSERVATION_TIMEOUT",f);return}
        fun later(){main.postDelayed({tick(op)},100)}
        if(f==null || now()-f.at !in 0..350 || op.lastFrame==f.id || op.dispatching){later();return}
        val boxes=o.controls?.invoke()
        if(boxes==null || PoolPowerAccess.researchForeground()!=true){write(op,"FAILED","NOT_READY");return}
        op.lastFrame=f.id
        op.powerPct?.let{pct->
            // This is the local W preset selector only. Never release a stroke.
            if(!authorized(op)||(!f.editor&&!f.aim)||!power(pct)||o.practice.target!=pct)
                write(op,"FAILED","NOT_READY",f)
            else write(op,"CONFIRMED",f=f,actual=JSONObject().put("powerPct",o.practice.target))
            return
        }
        if(op.source==null) {
            val old=synchronized(this){exposed[op.frame]} ?: run{write(op,"FAILED","STALE_FRAME");return}
            val oldFrame=f.copy(id=old.id,detection=old.detection,screen=old.screen,at=old.at,editor=old.editor)
            if(now()-old.at !in 0..3000 || !f.agrees(oldFrame)){write(op,"FAILED","STALE_FRAME");return}
            if(op.index!=null){
                val requested=oldFrame.balls[op.index]
                val src=f.balls.singleOrNull{it.number==requested.number&&(it.center-requested.center).length()<=.012}
                if(src==null||src.number==null||src.confidence<.74||!f.editor||f.balls.count{it.number==src.number}!=1){write(op,"FAILED","NOT_READY");return}
                op.source=src
                op.anchor=f.detection
            }else{
                op.source=f.balls.singleOrNull{it.number==0&&it.confidence>=.74}
                if(op.source==null||!f.aim){write(op,"FAILED","NOT_READY");return}
            }
        }
        val src=op.source ?: return
        val goal=op.target
        var drag:LabDrag?=null
        if(goal!=null){
            if(!f.editor){write(op,"FAILED","EDITOR_CLOSED");return}
            val v=f.balls.filter{it.number==src.number&&it.confidence>=.74}
            val found=v.singleOrNull()
            if(found==null){later();return}
            val original=op.anchor ?: run{write(op,"FAILED","STALE_FRAME");return}
            if(original.table!=f.detection.table || !PracticePlacement.sameOtherBalls(
                original.balls.filterNot{it.remembered},f.balls,src.number)){
                write(op,"FAILED","BOARD_CHANGED",f);return
            }
            if(op.delivered>0 && f.at<=op.delivered){later();return}
            if((found.center-goal).length()<=PracticePlacement.TOLERANCE){
                if(++op.confirmedFrames>=2){write(op,"CONFIRMED",f=f,actual=JSONObject().put("x",found.center.x).put("y",found.center.y));return}
                later();return
            }
            op.confirmedFrames=0
            val actual=JSONObject().put("x",found.center.x).put("y",found.center.y)
            val endpoint=if(op.delivered>0){
                // The previous finger may still be releasing; require independent
                // fresh observations of the same settled centre before correcting.
                if(f.at-op.delivered<650){later();return}
                val observed=op.observed
                if(observed==null||(observed-found.center).length()>.006){op.stableFrames=1;op.observed=found.center;later();return}
                if(++op.stableFrames<2){later();return}
                val finger=op.finger
                val before=op.beforeDrag
                val next=if(op.attempts<PracticePlacement.MAX_ATTEMPTS&&finger!=null&&before!=null)
                    PracticePlacement.correction(goal,finger,before,found.center) else null
                if(next==null){write(op,"FAILED","POSITION_MISMATCH",f,actual);return}
                next
            }else goal
            if(!PracticePlacement.safe(goal,found,f.balls,f.detection.pockets) ||
                !PracticePlacement.safe(endpoint,found,f.balls,f.detection.pockets)){
                write(op,"FAILED",if(op.delivered>0)"CORRECTION_BLOCKED" else "TARGET_BLOCKED",f,actual);return
            }
            op.finger=endpoint;op.beforeDrag=found.center;op.observed=null;op.stableFrames=0
            drag=LabDrag(f.detection.table.onScreen(found.center),f.detection.table.onScreen(endpoint))
        }else{
            if(!f.aim){later();return}
            val cue=f.detection.balls.indexOfFirst{it.number==0&&!it.remembered&&it.confidence>=.74}
            if(cue<0){later();return}
            if(op.delivered>0&&f.at<=op.delivered){later();return}
            when(val step=op.engine.read(f.detection,requireNotNull(op.angle),cue,delivered=op.delivered>0,
                patch=f.patch,practice=true,at=f.at,resetAngle=true,recoverOversteer=true,unrestrictedDrill=true)){
                AimStep.Abort->{write(op,"FAILED","AIM_UNCONFIRMED",f);return}
                AimStep.Locked->{write(op,"CONFIRMED",f=f,actual=JSONObject().put("angleDeg",f.detection.ui.aimAngle));return}
                AimStep.Wait->{later();return}
                is AimStep.Turn->drag=step.path
            }
        }
        if(++op.attempts>24){write(op,"FAILED","OBSERVATION_TIMEOUT",f);return}
        op.dispatching=true
        val sent=PoolPowerAccess.remotePractice(o,f,requireNotNull(drag),goal!=null,boxes.first,boxes.second,
            {authorized(op)}){ok->
            op.dispatching=false
            if(active(op)){
                if(!ok)write(op,"FAILED","GESTURE_INTERRUPTED") else {op.delivered=now();later()}
            }
        }
        if(!sent){op.dispatching=false;write(op,"FAILED","NOT_READY")}
    }
}
