package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Graduation is based only on current, measured trials, not cumulative
 * calibration averages or requested setup angles. No maximum training time. */
internal class AimMastery {
    private val block=mutableListOf<JSONObject>()
    private val proofs=ArrayDeque<JSONArray>()
    private val bands=Array(36){LongArray(4)}
    var evaluated=0
        private set
    val streak get()=proofs.size
    val complete get()=streak>=3
    val progress get()="ผ่าน $streak/3 ชุด • มุม ${block.size}/36"

    fun restart() { block.clear();proofs.clear() }
    fun restartBlock() { if(block.any{!accurate(it)})proofs.clear();block.clear() }

    fun record(planned:Int?,extra:Boolean,row:JSONObject,pixels:Double) {
        if(complete || planned==null) return
        val evidence=JSONObject()
        for(key in listOf("round","before_deg","goal_deg","actual_deg","error_deg","elapsed_ms","drags","parts","status"))
            if(row.has(key))evidence.put(key,row.get(key))
        evidence.put("planned_band",planned).put("travel_px",pixels)
        val bucket=bands[planned]
        bucket[0]++
        if(!accurate(evidence))bucket[1]++
        bucket[2]+=row.optLong("elapsed_ms")
        bucket[3]+=row.optInt("drags")
        if(extra) {
            // Extra weak-angle practice cannot replace a required band.
            if(!accurate(evidence)) proofs.clear()
            return
        }
        block.add(evidence)
        if(block.size<36)return
        evaluated++
        val passed=block.map{it.getInt("planned_band")}.toSet().size==36 &&
            block.all(::accurate) &&
            block.count{it.getLong("elapsed_ms")<=4000}>=35 &&
            block.count{it.getInt("drags")==1}>=33
        if(passed)proofs.addLast(JSONArray(block.toList())) else proofs.clear()
        block.clear()
    }

    private fun accurate(row:JSONObject):Boolean {
        // ALIGNED/zero drags is not evidence that we can rotate from this band.
        if(row.optString("status")!="LOCKED" || row.optInt("drags")<1)return false
        val before=row.optDouble("before_deg")
        val goal=row.optDouble("goal_deg")
        val actual=row.optDouble("actual_deg")
        val error=row.optDouble("error_deg")
        return listOf(before,goal,actual,error).all{it.isFinite()} &&
            abs(PoolAutoAim.error(goal,actual))<=PoolAutoAim.TOLERANCE+1e-9 &&
            error in 0.0..PoolAutoAim.TOLERANCE &&
            AimCoverage.band(PoolAutoAim.error(goal,before))==row.getInt("planned_band") &&
            abs(PoolAutoAim.error(goal,before))>=5.0
    }

    fun evidence()=JSONArray(proofs.toList())
    fun statistics()=JSONArray(bands.map { JSONArray(it.toList()) })
}
