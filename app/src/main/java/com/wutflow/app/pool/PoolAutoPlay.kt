package com.wutflow.app.pool

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** The WP worker owns all planning and persistence. Only a fresh frame
 * may propose one action. The UI thread consumes that exact proposal once.
 * STOP is terminal, including while a search or a gesture is in flight. */
internal class PoolAutoPlay(val settings:LabSettings,private val dataset:PoolAutoDataset,
    private val practice:PowerPractice) {
    private enum class Stage { WAIT, SEARCH, SPIN_OPEN, SPIN_VERIFY, AIM, TRACK }
    private var stage=Stage.WAIT
    val stageName get()=if (running) stage.name else "STOP"
    private val memory by lazy { dataset.memory() }
    private val halt=AtomicReference<String?>()
    private val pending=AtomicReference<LabAction?>()
    @Volatile private var busy=false
    @Volatile private var after=0L
    @Volatile private var status="รอภาพโต๊ะ"
    val running get()=halt.get()==null
    val label get()=halt.get()?.let { "หยุด • $it" } ?: status
    private var trial:LabTrial?=null
    private var reference:Detection?=null
    private var search:PoolShotOptimizer?=null
    private var aim=PoolAutoAim()
    private var screen:LabScreen?=null
    private var first=0L
    private var last=0L
    private var count=0
    private var stable=0
    private var spinFrames=0
    private var previousSpin:V?=null

    fun stop(reason:String) {
        halt.compareAndSet(null,reason)
        pending.set(null)
    }
    fun claim(action:LabAction,now:Long):Boolean {
        if (!running || busy || now-action.time !in 0..200 || !pending.compareAndSet(action,null)) return false
        busy=true
        return running
    }
    fun delivered(ok:Boolean,at:Long) {
        if (!ok) stop("ส่งคำสั่งไม่สำเร็จ")
        after=at+140
        busy=false
    }
    private fun offer(action:LabAction):LabAction? {
        if (!running || !pending.compareAndSet(null,action)) return null
        return action
    }
    private fun abort(reason:String):LabAction? { stop(reason);return null }
    fun interrupt() {
        val t=trial ?: return
        trial=null
        dataset.finish(t,null,LabResult("INTERRUPTED"),memory)
    }
    fun sample(at:Long,d:Detection?,keys:List<Int>) { trial?.observe(at,d,keys) }

    /** Return permission for the existing measured physics learner, never
     * a permission to shoot. A failed action cannot score a later shot. */
    fun complete(shot:JSONObject):Boolean {
        val t=trial ?: return false
        if (!shot.has("power_action")) return false
        val result=if (running) t.evaluate(shot) else LabResult("INTERRUPTED")
        shot.put("lab",t.summary(result))
        if (running) memory.record(settings,t.choice.key,result)
        dataset.finish(t,shot,result,memory)
        trial=null
        count++
        val pots=shot.optJSONArray("potted")
        val end=pots!=null && (0 until pots.length()).any { !settings.group.accepts(pots.getInt(it)) }
        if (!result.learn) stop("หลักฐานไม่ครบ • ${result.reason}")
        else if (result.scratch || end || 8 in t.trace.potted) stop("จบการทดลอง • ตรวจโต๊ะใหม่")
        else if (count>=settings.limit) stop("ครบ $count ช็อต")
        stage=Stage.WAIT
        reference=null
        search=null
        first=0L
        stable=0
        aim=PoolAutoAim()
        status="ประเมินแล้ว $count • รอโต๊ะ"
        return result.learn
    }

    private fun same(before:Detection,d:Detection):Boolean {
        if (before.balls.size!=d.balls.size || before.pockets.any { p->d.pockets.none { (it-p).length()<.018 } }) return false
        val a=before.table
        val b=d.table
        if (maxOf(abs(a.t-b.t),abs(a.l-b.l),abs(a.r-b.r),abs(a.b-b.b))>3) return false
        return before.known.all { ball->d.known.any { ball.id==it.id && (ball.p-it.p).length()<ball.radius*.34 } }
    }

    fun frame(image:Pixels,s:LabScreen,at:Long,d:Detection?,idle:Boolean,stableFrame:Boolean,
              moving:Boolean,model:Model,history:PullHistory,expert:PoolExpertModel):LabAction? {
        if (!running) return null
        if (!s.valid || image.w!=s.w || image.h!=s.h || screen?.let { it!=s }==true)
            return abort("ขนาดจอเปลี่ยน")
        screen=s
        if (last!=0L && at-last !in 1..500) return abort("ภาพขาดช่วง")
        last=at
        if (first==0L) first=at
        if (at-first>when(stage) {
                Stage.TRACK -> 30000
                Stage.SPIN_OPEN,Stage.SPIN_VERIFY -> 2500
                Stage.SEARCH -> 14000
                else -> 12000
            }) return abort("ยืนยันภาพไม่ทัน")
        if (stage!=Stage.SPIN_OPEN && stage!=Stage.SPIN_VERIFY && (d==null || d.ui.placing || d.balls.isEmpty())) {
            // Let the Android projection consent window leave the screen.
            if (stage==Stage.WAIT && count==0 && reference==null && at-first<2500 && d==null) return null
            return abort("อ่านโต๊ะไม่ได้")
        }
        if (busy || pending.get()!=null || at<after) return null
        if (stage==Stage.SPIN_OPEN) {
            val point=PoolAutoStroke.selector(image,requireNotNull(search?.winner).spin) ?: return null
            if (previousSpin?.let { (it-point).length()<2 }!=true) { previousSpin=point;return null }
            stage=Stage.SPIN_VERIFY
            first=at
            return offer(LabAction.Spin(s,at,point))
        }
        if (stage==Stage.SPIN_VERIFY && d==null) return null
        if (d==null || d.ui.placing || d.balls.isEmpty()) return abort("อ่านโต๊ะไม่ได้")
        if (stage==Stage.TRACK) return null
        if (moving) return abort("โต๊ะเคลื่อนก่อนยิง")
        val spin=d.ui.spin
        if (!d.ready || d.packed || d.known.none { it.id==0 } || PoolMouths.read(d.pockets)==null || spin==null || spin.length()>1 ||
            !idle || d.ui.aimAngle==null || !stableFrame || (d.ui.pull ?: 1.0)>.015) {
            stable=0
            if (stage!=Stage.WAIT && stage!=Stage.SPIN_VERIFY) return abort("ภาพหรือแถบแรงไม่ชัด")
            status="รอลูกครบ • แถบแรง • สปิน"
            return null
        }
        val base=reference
        if (base!=null && !same(base,d)) {
            if (stage!=Stage.WAIT) return abort("ตำแหน่งลูกเปลี่ยน")
            stable=0
            reference=null
        }
        if (stage==Stage.WAIT) {
            if (reference==null) reference=d
            if (++stable<4) return null
            search=PoolShotOptimizer(d,settings,model,history,expert,memory)
            stage=Stage.SEARCH
            first=at
        }
        val optimizer=requireNotNull(search)
        if (stage==Stage.SEARCH) {
            status="จำลองวิถี • ${count+1}/${settings.limit}"
            optimizer.step()
            if (!optimizer.done) return null
            val winner=optimizer.winner ?: return abort("ไม่มีทางแทงที่ยืนยันได้")
            practice.select(winner.percent)
            first=at
            if ((winner.spin-spin).length()>.10) {
                val point=d.ui.spinButton ?: return abort("หาปุ่มสปินไม่ได้")
                if (!settings.spin || point.x<=d.table.r || point.y>=d.table.t) return abort("ยืนยันสปินไม่ได้")
                stage=Stage.SPIN_OPEN
                status="ตรวจปุ่มสปิน"
                previousSpin=null
                spinFrames=0
                return offer(LabAction.Spin(s,at,point))
            }
            stage=Stage.AIM
        }
        val c=requireNotNull(optimizer.winner)
        if (stage==Stage.SPIN_VERIFY) {
            if ((spin-c.spin).length()>.10) { spinFrames=0;return null }
            if (++spinFrames<3) return null
            first=at
            stage=Stage.AIM
        }
        if ((spin-c.spin).length()>.10) return abort("สปินเปลี่ยน")
        status="เล็งลูก ${c.route.ball} • ${c.percent}% • ${count+1}/${settings.limit}"
        when (val next=aim.read(d,c.route)) {
            AimStep.Abort -> return abort("ยืนยันมุมไม่ได้")
            AimStep.Wait -> return null
            is AimStep.Turn -> return offer(LabAction.Rotate(s,at,next.path))
            AimStep.Locked -> Unit
        }
        val plan=practice.currentPlan() ?: return null
        if (plan.frame!==d || !PoolAutoStroke.valid(plan,s,c,at,settings.cap)) return abort("แถบแรงไม่ตรง")
        val forecast=optimizer.freeze(d,c)
        if (!PoolUncertainty.safe(forecast,c.route,settings.group)) return abort("วิถีจริงก่อนแทงเสี่ยงฟาวล์")
        val t=LabTrial(settings,c,plan,forecast,model,optimizer.speed(c.percent),expert.activeOutputs,memory.scored)
        dataset.begin(t,image)
        trial=t
        first=at
        stage=Stage.TRACK
        status="รอลูกหยุด • ${c.percent}% • ${count+1}/${settings.limit}"
        return offer(LabAction.Shoot(s,at,plan))
    }
}
