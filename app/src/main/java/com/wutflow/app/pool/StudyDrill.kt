package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.roundToInt

internal enum class StudyDrill(val title:String) {
    GAME("เล่นต่อเนื่อง"), AUTO("บอทเลือกและจัดโจทย์"), DIRECT("ชนตรง"), CUT("ชนเฉียง"), BANK("ชิ่ง"), SPIN("สปิน"), SOLO("ฝึกยิงลูกเปล่า")
}

/** Coordinates are relative to the observed cloth height, not display pixels. */
internal data class StudyLayout(val drill:StudyDrill,val cue:V,val target:V,val pocket:Int?,val spin:V,val level:Int=0,val tolerance:Double=TOLERANCE) {
    val cueOnly get()=pocket==null
    val soloPower get()=level.takeIf { drill==StudyDrill.SOLO }
    init {
        if (drill==StudyDrill.SOLO) require(cueOnly && spin==V.ZERO && level in SoloPractice.MIN_POWER..100)
    }
    fun railRoute(d:Detection):LabRoute {
        require(cueOnly && matches(d))
        val ray=target-d.balls.single().center
        return LabRoute(0,null,(ray.degrees()+360)%360,0.0,ray.length(),ray.length(),false,kick=2)
    }
    fun accepts(r:LabRoute)=if (cueOnly) r.ball==0 && (drill==StudyDrill.SOLO || r.kick==2) && r.pocket==null && !r.bank && r.second==null
        else r.pocket==pocket && r.second==null && r.kick==null && when (drill) {
        StudyDrill.CUT -> !r.bank && r.cut in .30..1.10
        else -> !r.bank && r.cut<.10
    }
    fun matches(d:Detection):Boolean {
        val white=d.balls.singleOrNull { it.number==0 } ?: return false
        if (cueOnly) return d.positionsOnly && d.balls.size==1 && white.confidence>=.74 && !white.remembered &&
            (white.center-cue).length()<=tolerance
        val other=d.balls.singleOrNull { it.number!=0 } ?: return false
        return d.positionsOnly && white.confidence>=.74 && !white.remembered && !other.remembered &&
            !other.blackCandidate && other.tint!=null && (white.center-cue).length()<=tolerance &&
            (other.center-target).length()<=tolerance
    }
    fun json()=JSONObject().put("drill",drill.name).put("cue",cue.vector()).put("target",target.vector())
        .put("pocket",pocket).put("cue_only",cueOnly).put("level",level).put("spin",spin.vector()).put("tolerance_h",tolerance)

    companion object {
        const val TOLERANCE=.010
        fun read(o:JSONObject):StudyLayout {
            fun vector(key:String)=o.getJSONArray(key).let { V(it.getDouble(0),it.getDouble(1)) }
            return StudyLayout(StudyDrill.valueOf(o.getString("drill")),vector("cue"),vector("target"),
                o.optInt("pocket",-1).takeIf { it>=0 },vector("spin"),o.getInt("level"),o.getDouble("tolerance_h"))
        }
        fun choose(mode:StudyDrill,n:Int,spin:Boolean,plan:JSONObject?):StudyLayout {
            require(mode!=StudyDrill.GAME && mode!=StudyDrill.SOLO)
            val choices=listOfNotNull(StudyDrill.DIRECT,StudyDrill.CUT,StudyDrill.BANK,StudyDrill.SPIN.takeIf { spin })
            // Alternate fixed coverage and review of the weakest TRAIN topic.
            val topic=when {
                mode!=StudyDrill.AUTO -> mode
                n%(choices.size+1)<choices.size -> choices[n%(choices.size+1)]
                plan==null -> choices[n%choices.size]
                else -> {
                    val ranked=choices.sortedBy { item ->
                        val rows=plan.keys().asSequence().filter { it.startsWith(item.title) }.mapNotNull { plan.optJSONObject(it) }.toList()
                        rows.maxOfOrNull { it.optDouble("error",0.0)+.03/(it.optInt("groups")+1) } ?: .12
                    }
                    if (n/(choices.size+1)%3==2) ranked.first() else ranked.last()
                }
            }
            val i=if (mode==StudyDrill.AUTO) n/(choices.size+1) else n
            val x=.48+listOf(0.0,-.08,.05)[i%3]
            val tip=if (topic==StudyDrill.SPIN) listOf(V(0.0,.25),V(0.0,-.25),V(.25,0.0),V(-.25,0.0))[i%4] else V.ZERO
            return when (topic) {
                StudyDrill.CUT -> StudyLayout(topic,V(.43+.04*(i%3),.75),V(.96,.29),1,tip)
                StudyDrill.BANK -> StudyLayout(topic,V(.55,.55),V(.55+listOf(.0,.13,-.11)[i%3],.03),null,tip)
                StudyDrill.SPIN -> if (tip.x!=0.0) StudyLayout(topic,V(.55,.55),V(.55,.03),null,tip)
                    else StudyLayout(topic,V(1.0,.5),V(x,.5*x),0,tip)
                else -> StudyLayout(topic,V(1.0,.5),V(x,.5*x),0,tip)
            }.copy(level=i%4)
        }
    }
}

internal enum class TableEdit(val title:String) {
    CLEAR("ล้างสนามฝึก"), ADD("เพิ่มลูกเป้า"), CUE("วางลูกขาว"), TARGET("วางลูกเป้า")
}

/** Only the separately opted-in editor path uses these tools. The normal practice
 * loop can neither request a reset here nor wait for a palette. */
internal data class StudyTools(val clear:V,val ball:V,val page:Int) {
    companion object {
        fun read(f:Pixels,b:Bounds):StudyTools? {
            if (b.h<260 || b.w.toDouble()/b.h !in 1.96..2.04) return null
            val s=b.h/390.0
            fun point(x:Int,y:Int)=V((b.l+b.r)*.5+x*s,b.t+y*s)
            fun pixel(x:Int,y:Int):Int {
                val p=point(x,y)
                val u=p.x.roundToInt()
                val v=p.y.roundToInt()
                return if (u in 0 until f.w && v in 0 until f.h) f[u,v] else 0
            }
            fun red(c:Int)=c shr 16>135 && (c shr 8 and 255)<85 && (c and 255)<95
            fun blue(c:Int)=c shr 16<85 && (c shr 8 and 255) in 40..135 && (c and 255)>110
            fun white(c:Int)=minOf(c shr 16,c shr 8 and 255,c and 255)>175
            // Both sides of slot three and its number disk. Slot three is red
            // on the solids page and blue on the stripes page. Neither is black.
            fun sides(x:Int,test:(Int)->Boolean)=listOf(-14,14).all { dx ->
                (-5..5).count { dy -> test(pixel(x+dx,-64+dy)) }>=7
            }
            val page=when {
                sides(-286,::red) && sides(-336,::blue) -> 1
                sides(-286,::blue) && sides(-235,::red) -> 2
                else -> return null
            }
            if ((-7..7).sumOf { i -> (-6..6).count { j -> white(pixel(-286+i,-64+j)) } }<38) return null
            // Orange rectangle with lettering and separate circular red X.
            for (x in listOf(292,349)) for (y in -78..-50 step 4) {
                val c=pixel(x,y)
                if (c shr 16<175 || (c shr 8 and 255) !in 55..178 || (c and 255)>80) return null
            }
            if (!sides(394,::red) || !white(pixel(394,-64))) return null
            if ((-19..19).sumOf { i -> (-16..16).count { j -> white(pixel(321+i,-64+j)) } }<45) return null
            return StudyTools(point(321,-64),point(-286,-64),page)
        }
    }
}

internal fun Bounds.onScreen(v:V)=V(l+w*v.x*.5,t+h*v.y)

/** Every gesture consumes a new stable observation. Its result needs a second
 * observation before even a correction is permitted. Never retry a tap. */
internal class StudyTable(val goal:StudyLayout) {
    private var anchor:Detection?=null
    private var tools:StudyTools?=null
    private var first=0L
    private var last=0L
    private var frames=0
    private var issued:LabAction.Edit?=null
    private var cleared=false
    private var added=false
    private var moves=0
    private var correction=V.ZERO
    private var correctKind:TableEdit?=null
    var ready=false
        private set
    var failure:String?=null
        private set
    var status="ตรวจสนามฝึก"
        private set
    private fun reset() { frames=0;anchor=null }
    private fun fail(message:String):LabAction.Edit? { failure=message;return null }
    private fun same(a:Detection,b:Detection)=a.table==b.table && a.balls.size==b.balls.size &&
        a.balls.all { old -> b.balls.count { ball ->
            (ball.number==0)==(old.number==0) && (ball.center-old.center).length()<=.006
        }==1 }

    private fun safe(d:Detection)=d.positionsOnly && !d.ui.placing && !d.ui.aimOnly && d.ui.prohibited==null &&
        d.balls.count { it.number==0 && it.confidence>=.74 }==1 && d.balls.size in 1..16 &&
        d.balls.none { it.remembered || it.radius !in .014.. .04 || it.center.x !in .01..1.99 || it.center.y !in .01.. .99 } &&
        powerBarHint(d.ui,true)==null && PoolMouths.read(d.pockets)!=null

    fun current(f:Pixels,d:Detection?)=d!=null && safe(d) && issued?.let {
        same(it.before,d) && StudyTools.read(f,d.table)==it.tools
    }==true

    fun observe(f:Pixels,s:LabScreen,at:Long,d:Detection?,stable:Boolean,confirmed:(LabAction.Edit,Detection)->Unit):LabAction.Edit? {
        if (failure!=null || ready) return null
        val previous=issued
        if (previous!=null && at-previous.time>8000) return fail("จัดลูกไม่สำเร็จ • ไม่สั่งซ้ำ")
        if (d==null || !stable || !safe(d)) { reset();return null }
        // Once the layout matches, no toolbar is needed for aiming or shooting.
        val panel=if (goal.matches(d)) null else StudyTools.read(f,d.table)
        if (panel==null && !goal.matches(d)) {
            reset()
            status="รอเครื่องมือจัดลูก"
            return null
        }
        if (frames==0 || at-last !in 1..500 || anchor?.let { !same(it,d) }!=false || tools!=panel) {
            frames=0
            first=at
            anchor=d
            tools=panel
        }
        last=at
        frames++
        if (frames<8 || at-first<1000) return null
        val cue=d.balls.single { it.number==0 }
        val other=d.balls.singleOrNull { it.number!=0 }
        if (previous!=null) {
            val old=previous.before
            if (old.table!=d.table) return fail("ขนาดโต๊ะเปลี่ยน")
            val oldCue=old.balls.single { it.number==0 }
            val oldTarget=old.balls.singleOrNull { it.number!=0 }
            val valid=when (previous.kind) {
                TableEdit.CLEAR -> d.balls.size==1 && (cue.center-V(1.0,.5)).length()<.04
                TableEdit.ADD -> other!=null && !other.blackCandidate && other.tint!=null &&
                    (oldCue.center-cue.center).length()<=.010
                TableEdit.CUE -> d.balls.size==old.balls.size && (oldTarget==null || other!=null &&
                    (oldTarget.center-other.center).length()<=.010) && (oldCue.center-cue.center).length()>.004
                TableEdit.TARGET -> d.balls.size==2 && other!=null && oldTarget!=null &&
                    (oldCue.center-cue.center).length()<=.010 && (oldTarget.center-other.center).length()>.004
            }
            if (!valid) return fail("ไม่เห็นผลจัดลูกตามคำสั่ง • ไม่สั่งซ้ำ")
            confirmed(previous,d)
            issued=null
            correction=V.ZERO
            correctKind=null
            if (previous.kind!=TableEdit.CLEAR) {
                val white=previous.kind==TableEdit.CUE
                val seen=if (white) cue.center else requireNotNull(other).center
                val destination=if (white) goal.cue else goal.target
                if ((seen-destination).length()>goal.tolerance) {
                    correctKind=if (white) TableEdit.CUE else TableEdit.TARGET
                    val residual=d.table.point(previous.path.to.x,previous.path.to.y)-seen
                    if (residual.length()<=.06) correction=residual
                }
            }
        }
        if (goal.matches(d)) {
            ready=true
            status="ยืนยันตำแหน่งแล้ว"
            return null
        }
        if (panel==null) return null
        val resetRequired=goal.cueOnly && other!=null || d.balls.size>2 || other?.blackCandidate==true ||
            other!=null && (other.tint==null || (other.center-goal.cue).length()<.10)
        val kind=when {
            resetRequired -> TableEdit.CLEAR
            (cue.center-goal.cue).length()>goal.tolerance -> TableEdit.CUE
            other==null -> TableEdit.ADD
            else -> TableEdit.TARGET
        }
        val path=when (kind) {
            TableEdit.CLEAR -> {
                if (cleared || moves>0 || added) return fail("ยืนยันสนามไม่ได้ • ไม่ล้างซ้ำ")
                cleared=true
                LabDrag(panel.clear,panel.clear)
            }
            TableEdit.ADD -> {
                if (added) return fail("ยืนยันลูกเป้าไม่ได้ • ไม่เพิ่มซ้ำ")
                added=true
                LabDrag(panel.ball,d.table.onScreen(goal.target))
            }
            else -> {
                if (++moves>5) return fail("ปรับตำแหน่งไม่สำเร็จ • งดแทง")
                val white=kind==TableEdit.CUE
                val source=if (white) cue else requireNotNull(other)
                val end=(if (white) goal.cue else goal.target)+(if (correctKind==kind) correction else V.ZERO)
                if (end.x !in .12..1.88 || end.y !in .12.. .88) return fail("จุดวางใกล้ขอบเกินไป")
                LabDrag(d.table.onScreen(source.center),d.table.onScreen(end))
            }
        }
        reset()
        status=kind.title
        return LabAction.Edit(s,at,path,kind,goal,d,panel).also { issued=it }
    }
}
