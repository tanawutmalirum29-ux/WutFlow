package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal fun PoolGroup.thaiName()=when(this) {
    PoolGroup.LAUNCH->"แรงเริ่มต้น";PoolGroup.FLAT->"ความฝืด";PoolGroup.RAIL->"ขอบโต๊ะ"
    PoolGroup.COLLISION->"ลูกชนกัน";PoolGroup.SPIN->"สปิน";PoolGroup.SLIDE->"ช่วงไถล"
    PoolGroup.ROLL->"ช่วงกลิ้ง";PoolGroup.OBJECT->"ลูกสี";PoolGroup.CUE->"ลูกขาว"
    PoolGroup.TRACKING->"ติดตามภาพ";PoolGroup.POCKET->"หลุม"
}
internal fun PoolParameter.thaiName()=when(this) {
    PoolParameter.SPEED->"ความเร็วเริ่มต้น";PoolParameter.DRAG->"แรงหน่วงรวม"
    PoolParameter.CUSHION->"แรงสะท้อนขอบ";PoolParameter.RESTITUTION->"แรงส่งต่อเมื่อชนลูก"
    PoolParameter.SPIN->"อิทธิพลสปิน";PoolParameter.RELEASE_OFFSET->"ชดเชยความเร็วตอนปล่อยไม้"
    PoolParameter.FULL_RELEASE->"ความเร็วปล่อยไม้เต็มแรง";PoolParameter.FULL_CORRECTION->"ชดเชยเต็มแรง"
    PoolParameter.SLIDE_DRAG->"แรงหน่วงช่วงไถล";PoolParameter.CENTRE_SLIDE_DRAG->"แรงหน่วงไถล สปินกลาง"
    PoolParameter.FULL_SLIDE_DRAG->"แรงหน่วงไถลเต็มแรง";PoolParameter.CONTACT_SLIDE_DRAG->"แรงหน่วงไถลหลังชน"
    PoolParameter.ROLL_DRAG->"แรงหน่วงช่วงกลิ้ง";PoolParameter.RAIL_NORMAL->"ลูกสีเด้งตั้งฉากขอบ"
    PoolParameter.RAIL_TANGENT->"ลูกสีไถลตามขอบ";PoolParameter.CUE_ROLL_RAIL_NORMAL->"ลูกขาวเด้งตั้งฉากขอบ"
    PoolParameter.CUE_ROLL_RAIL_TANGENT->"ลูกขาวไถลตามขอบ";PoolParameter.FULL_RAIL_NORMAL->"เด้งตั้งฉากเต็มแรง"
    PoolParameter.FULL_RAIL_TANGENT->"ไถลตามขอบเต็มแรง";PoolParameter.DIAGONAL_TANGENT->"ไถลขอบมุมเฉียง"
    PoolParameter.QUICK_CUT_TANGENT->"ไถลขอบหลังชิ่งเร็ว";PoolParameter.FAST_TANGENT->"ไถลขอบความเร็วสูง"
    PoolParameter.EARLY_NORMAL->"เด้งขอบช่วงต้น";PoolParameter.IMPACT_NORMAL->"แรงเด้งขอบแนวตั้งฉาก"
    PoolParameter.IMPACT_TANGENT->"แรงไหลขนานขอบ";PoolParameter.SLOW_CUE_LIMIT->"เกณฑ์ความเร็วลูกขาวต่ำ"
    PoolParameter.ROLL_GAP_MS->"ระยะห่างเฟรมสูงสุด";PoolParameter.CONTACT_TOLERANCE->"ความคลาดเคลื่อนจุดชน"
    PoolParameter.CORNER_WIDTH->"ความกว้างหลุมมุม";PoolParameter.SIDE_WIDTH->"ความกว้างหลุมข้าง"
    PoolParameter.ACTIVE_FRACTION->"เกณฑ์ตรวจแถบแรงซ้าย"
    PoolParameter.SQUARE_RETURN->"แรงสะท้อนขอบตรงช่วงครึ่งแรง"
    PoolParameter.RELEASE_25->"ความเร็วปล่อยไม้ 25%"
    PoolParameter.RELEASE_30->"ความเร็วปล่อยไม้ 30%"
    PoolParameter.RELEASE_50->"ความเร็วปล่อยไม้ 50%"
    PoolParameter.RELEASE_75->"ความเร็วปล่อยไม้ 75%"
    PoolParameter.RELEASE_100->"ความเร็วปล่อยไม้ 100%"
}
internal fun PoolParameter.thaiUnit()=when(unit) {
    "H/s"->"ความสูงโต๊ะ/วินาที";"H/s²"->"ความสูงโต๊ะ/วินาที²";"H"->"ความสูงโต๊ะ"
    "ratio"->"สัดส่วน";"gain"->"ตัวคูณ";"ms"->"มิลลิวินาที";else->unit
}
internal fun PoolParameter.adjustmentHint()=when(this) {
    PoolParameter.SPEED -> "เพิ่มค่า → ความเร็วออกตัวสูงขึ้น"
    PoolParameter.DRAG -> "เพิ่มค่า → ระยะวิ่งโดยทั่วไปสั้นลง"
    PoolParameter.CUSHION -> "เพิ่มค่า → เก็บแรงหลังชนขอบได้มากขึ้น"
    PoolParameter.RESTITUTION -> "เพิ่มค่า → ลูกที่โดนชนรับแรงมากขึ้น"
    PoolParameter.SPIN -> "เพิ่มค่า → ผลจากสปินต่อทิศและความเร็วมากขึ้น"
    PoolParameter.RELEASE_OFFSET -> "เพิ่มค่า → ชดเชยความเร็วเริ่มต้นมากขึ้น"
    PoolParameter.CENTRE_SLIDE_DRAG -> "เพิ่มค่า → ไถลช่วงแรกสั้นลงเมื่อใช้สปินกลาง"
    PoolParameter.ROLL_DRAG -> "เพิ่มค่า → ลูกกลิ้งสั้นลงก่อนหยุด"
    PoolParameter.IMPACT_NORMAL -> "เพิ่มค่า → ลูกเด้งตั้งฉากขอบแรงขึ้นในกรณีที่สูตรนี้ทำงาน"
    PoolParameter.IMPACT_TANGENT -> "เพิ่มค่า → ลูกคงแรงตามแนวขอบมากขึ้นในกรณีที่สูตรนี้ทำงาน"
    PoolParameter.SQUARE_RETURN -> "เพิ่มค่า → ลูกขาวเก็บแรงหลังชิ่งตรงครั้งแรกที่แรงกลางมากขึ้น"
    PoolParameter.RELEASE_25,PoolParameter.RELEASE_30,PoolParameter.RELEASE_50,PoolParameter.RELEASE_75,PoolParameter.RELEASE_100 ->
        "เพิ่มค่า → ความเร็วปล่อยในช่วงแรงใกล้เคียงสูงขึ้นเมื่อไม่มีประวัติแรงที่เชื่อถือได้"
    else -> "ค่าที่ใช้ในสูตรปัจจุบัน (อ่านอย่างเดียว)"
}
internal val PoolParameter.editorStep get()=when(this) {
    PoolParameter.SPIN,PoolParameter.RELEASE_OFFSET->.005
    PoolParameter.SPEED->.05
    else->.01
}
internal fun PoolParameter.stepped(value:Double,direction:Int):Double? {
    val r=range?:return null
    return normalize((value+editorStep*direction).coerceIn(r.start,r.endInclusive))
}
internal data class FormulaSuggestion(val parameter:PoolParameter,val value:Double,val sourceDigest:String,val evidence:String="")

/** Bounded local search on actual comparable stops. Search one-at-a-time
 * parameter changes, using independent sessions when available; otherwise mark
 * advice provisional. Do not accept new wrong pots. Never writes a profile. */
internal object PoolFormulaAdvisor {
    private data class Score(val a:Double,val b:Double)
    private fun score(r:JSONObject?,forFitting:Boolean=true):Score? {
        if(r?.optString("status") !in setOf("MEASURED_COMPARISON","MEASURED_ENDPOINT_COMPARISON"))return null
        fun stop(side:String)=r!!.optJSONObject(side)?.optJSONObject("metrics")?.run {
            val rows=optJSONArray("stops")?:return@run emptyMap()
            (0 until rows.length()).associate { rows.getJSONObject(it).let { v->v.getInt("ball") to v.getDouble("error_h") } }
        }.orEmpty()
        fun pots(side:String)=r!!.optJSONObject(side)?.optJSONObject("metrics")?.optJSONArray("pot_mismatch")?.let {
            (0 until it.length()).map { j->it.getInt(j) }.toSet()
        }?:emptySet<Int>()
        val a=stop("a");val b=stop("b")
        if(a.isEmpty() || a.keys!=b.keys || a.values.any{!it.isFinite()} || b.values.any{!it.isFinite()})return null
        if(forFitting&&!pots("a").containsAll(pots("b")))return null
        return Score(a.values.average(),b.values.average())
    }
    private fun fmt(d:Double)=String.format(Locale.US,"%.2f",100*d)
    private fun px(d:Double)=String.format(Locale.US,"%.1f",d)
    /** Endpoint coordinates are relative to table top-left in the frozen capture;
     * positive signed X/Y means right/down, not a direction of physical velocity. */
    private fun explain(r:JSONObject):String {
        fun rows(side:String):Map<Int,JSONObject> {
            val a=r.optJSONObject(side)?.optJSONObject("metrics")?.optJSONArray("stops")?:return emptyMap()
            return (0 until a.length()).map{a.getJSONObject(it)}.associateBy{it.getInt("ball")}
        }
        val a=rows("a");val b=rows("b")
        val candidates=a.values.filter{it.getInt("ball") in b.keys && it.has("actual_px") && it.has("predicted_px")}
            .sortedByDescending{it.optDouble("error_px",0.0)}.take(3)
        val info=buildString {
            val power=r.optDouble("measured_power")
            if(power.isFinite())append("\nแรงที่วัดจริง ${px(power*100)}%")
            if(r.optString("rail_group")=="bank")append(" • พบชนขอบ")
            if(r.optString("contact_group")=="collision")append(" • พบชนลูก")
            if(r.optJSONArray("reasons")?.toString()?.contains("SPIN_UNVERIFIED")==true)append(" • ไม่ยืนยันสปิน")
            for(old in candidates) {
                val next=b.getValue(old.getInt("ball"))
                fun point(v:JSONArray?)=v?.let{"(${px(it.optDouble(0))}, ${px(it.optDouble(1))})"}?:"–"
                append("\nลูก ${if(old.getInt("ball")==0)"ขาว" else old.getInt("ball").toString()}: จริง ${point(old.optJSONArray("actual_px"))} px")
                append("\nA ${point(old.optJSONArray("predicted_px"))} · คลาด ${px(old.getDouble("error_px"))} px")
                append(" (Δx ${px(old.optDouble("dx_px"))}, Δy ${px(old.optDouble("dy_px"))})")
                append("\nB ${point(next.optJSONArray("predicted_px"))} · คลาด ${px(next.optDouble("error_px"))} px")
            }
            if(candidates.isNotEmpty())append("\nพิกัดจากซ้ายบนโต๊ะ • Δ+ คือขวา/ล่าง")
        }
        return info
    }
    fun replayText(r:JSONObject?):String {
        if(r==null)return "ยังไม่มีช็อตจริงในเครื่อง • อัดหรือเก็บช็อตใหม่แล้วลองอีกครั้ง"
        val s=score(r,forFitting=false)
        if(s!=null) {
            val warning=if(score(r)==null)"\nB ทำนายลูกลงหลุมผิดเพิ่ม • ไม่ใช้เพื่อแนะนำค่า" else ""
            val spin=if(r.optJSONArray("reasons")?.toString()?.contains("SPIN_UNVERIFIED")==true)" (สปินไม่ยืนยัน)" else ""
            val prior=if(r.optJSONArray("reasons")?.toString()?.contains("MODEL_PRIOR_UNMEASURED")==true)" • ความเร็วจากสูตรตั้งต้น ไม่ใช่ค่าที่วัดจริง" else ""
            return (if(r.optString("status")=="MEASURED_ENDPOINT_COMPARISON")"วัดเฉพาะจุดหยุด$spin • " else "")+
                "ช็อตจริงล่าสุด • คลาดตำแหน่งหยุดเฉลี่ย A ${fmt(s.a)}% → B ${fmt(s.b)}% ของความสูงโต๊ะ$prior\nสีเขียวผลจริง · ฟ้า A · ส้ม B"+warning+explain(r)
        }
        return "ช็อตจริงล่าสุดยังเทียบตำแหน่งหยุดไม่ได้ • ${r.optString("status")} ${r.optJSONArray("reasons") ?: ""}\nไม่สรุปความแม่นยำจากคำทำนายล้วน"
    }
    fun suggest(p:PoolParameter,base:PoolPhysicsProfile,rows:List<JSONObject>,
                replay:(String,PoolPhysicsProfile,PoolPhysicsProfile)->JSONObject?):Pair<FormulaSuggestion?,String> =
        find(listOf(p),base,rows,replay)
    fun suggestAny(p:PoolParameter,base:PoolPhysicsProfile,rows:List<JSONObject>,
                   replay:(String,PoolPhysicsProfile,PoolPhysicsProfile)->JSONObject?):Pair<FormulaSuggestion?,String> =
        find((listOf(p,PoolParameter.ROLL_DRAG,PoolParameter.SPEED,PoolParameter.RELEASE_OFFSET,
            PoolParameter.CENTRE_SLIDE_DRAG,PoolParameter.CUSHION,PoolParameter.DRAG,
            PoolParameter.IMPACT_NORMAL,PoolParameter.IMPACT_TANGENT,PoolParameter.RESTITUTION,PoolParameter.SPIN)+PoolParameter.writable)
            .filter{it.editable}.distinct(),base,rows,replay)

    private fun find(params:List<PoolParameter>,base:PoolPhysicsProfile,rows:List<JSONObject>,
                     replay:(String,PoolPhysicsProfile,PoolPhysicsProfile)->JSONObject?):Pair<FormulaSuggestion?,String> {
        if(params.none{it.editable})return null to "ค่านี้อ่านอย่างเดียว"
        val valid=rows.filter { it.optBoolean("has_snapshot") }.take(6).mapNotNull { row->
            val id=row.getString("shot_id")
            val comparison=replay(id,base,base)
            val s=score(comparison)?:return@mapNotNull null
            row to s.a
        }.take(4)
        if(valid.isEmpty()) {
            val latest=rows.firstOrNull()
            val detail=latest?.let{row->if(row.optBoolean("has_snapshot"))
                replayText(replay(row.getString("shot_id"),base,base)) else "ช็อตล่าสุดขาดภาพ/แนว/แรงก่อนยิง"}
                ?: "ยังไม่มีช็อตจริงในเครื่อง"
            return null to "ยังแนะนำค่าไม่ได้ • ${rows.size} ช็อตในรายการล่าสุด\n$detail\nย่อเมนูให้เห็นโต๊ะเต็ม ยิงจนแถบแรงกลับ แล้วเปิดปรับสูตรอีกครั้ง"
        }
        val firstSession=valid.first().first.optString("session_id")
        val withheld=valid.filter{it.first.optString("session_id")==firstSession}
        val training=valid.filter{it.first.optString("session_id")!=firstSession}
        val separate=firstSession.isNotBlank()&&firstSession!="null"&&training.isNotEmpty()&&
            training.all{it.first.optString("session_id").let{v->v.isNotBlank()&&v!="null"}}
        val search=if(separate)training else valid
        val verify=if(separate)withheld else emptyList()
        data class Result(val p:PoolParameter,val v:Double,val error:Double,val before:Double,val after:Double,
                          val testedBefore:Double?,val testedAfter:Double?)
        val before=search.map{it.second}.average()
        val vb=verify.map{it.second}.takeIf{it.isNotEmpty()}?.average()
        val choices=params.flatMap { parameter->
            listOf(-1,1).mapNotNull{parameter.stepped(base.value(parameter.id),it)}.distinct()
                .filter{it!=base.value(parameter.id)}.map{parameter to it}
        }
        val best=choices.mapNotNull { (parameter,v)->
            if(Thread.currentThread().isInterrupted)return null to "หยุดการตรวจข้อมูลแล้ว"
            val next=base.experiment(mapOf(parameter.id to v),base.revision+1)
            val measure:(List<Pair<JSONObject,Double>>)->List<Score> = { set->
                set.mapNotNull{replay(it.first.getString("shot_id"),base,next)?.let(::score)}
            }
            val t=measure(search)
            if(t.size!=search.size)return@mapNotNull null
            val after=t.map{it.b}.average()
            if(after>=before*.99)return@mapNotNull null
            Result(parameter,v,after,before,after,null,null)
        }.sortedBy{it.error}.take(2).mapNotNull { c->
            if(!separate)return@mapNotNull c
            val next=base.experiment(mapOf(c.p.id to c.v),base.revision+1)
            val h=verify.mapNotNull{replay(it.first.getString("shot_id"),base,next)?.let(::score)}
            if(h.size!=verify.size)return@mapNotNull null
            val va=h.map{it.b}.average()
            if(va>=vb!!*.99)return@mapNotNull null
            c.copy(error=va,testedBefore=vb,testedAfter=va)
        }.minByOrNull{it.error}
        return if(best==null) null to "ไม่พบค่าที่ช่วยลดความคลาดตำแหน่งหยุดใน ${valid.size} ช็อตจริง • เก็บข้อมูลเพิ่มเติมได้"
        else {
            val message="แนะนำทดลอง ${best.p.thaiName()} ${base.value(best.p.id)} → ${best.v}"+
                "\nช็อตจริง ${search.size} ช็อต: ${fmt(best.before)}% → ${fmt(best.after)}%"+
                (if(separate) "\nทดสอบอีก session ${verify.size} ช็อต: ${fmt(best.testedBefore!!)}% → ${fmt(best.testedAfter!!)}%"
                else "\nทดลองจาก ${search.size} ช็อตจริง ยังไม่รับรองความแม่นยำ")
            val next=base.experiment(mapOf(best.p.id to best.v),base.revision+1)
            val example=(if(separate)verify else search).first().first.getString("shot_id")
            val detail=replay(example,base,next)?.let(::explain).orEmpty()
            val reason=message+"\nเหตุผล: เปรียบเทียบทุกค่าที่ลองจากช็อตเดียวกัน พบว่าค่านี้ลดความคลาดจุดหยุดได้มากที่สุดในชุดที่ผ่านเกณฑ์"+
                "\n${best.p.adjustmentHint()} (ลอง ${best.p.editorStep} ต่อรอบ • ช่วง ${best.p.range})"+
                "\nเป็นข้อสันนิษฐานจากผลเปรียบเทียบ ไม่ได้พิสูจน์สาเหตุเฉพาะ"+detail+
                "\nวัดเฉพาะตำแหน่งหยุด (% ความสูงโต๊ะ) สปินอาจยังไม่ยืนยัน • ไม่เปิดใช้สูตรจริงอัตโนมัติ"
            FormulaSuggestion(best.p,best.v,base.digest,reason) to reason
        }
    }
}
