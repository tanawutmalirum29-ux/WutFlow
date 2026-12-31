package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Local feedback only. A lane is an angle relative to the current cue,
 * never a reusable touch coordinate. Keep the last few observations so a
 * change in the game's sensitivity can displace the old calibration. */
internal class PoolSwipeMemory(private val state:JSONObject,screen:LabScreen,height:Int,
                               private val fit:Boolean?=null,private val drillSeed:Boolean=false) {
    private val key="${screen.sw}x${screen.sh}/${screen.w}x${screen.h}/${(height+8)/16}"
    private val profiles=state.optJSONObject("swipes_v1") ?: JSONObject()
    private val rows=profiles.optJSONArray(key) ?: JSONArray()
    private val gains=ArrayDeque<Double>()
    private val lanes=mutableMapOf<Int,MutableList<Int>>()
    var dirty=false
        private set

    init {
        for (i in 0 until rows.length()) {
            val row=rows.optJSONArray(i) ?: continue
            val gain=row.optDouble(1)
            if (abs(gain) in .01..2.0) apply(row.getInt(0),gain,row.optInt(2,0))
        }
    }

    private fun apply(lane:Int,gain:Double,retry:Int) {
        gains.addLast(gain)
        if (gains.size>9) gains.removeFirst()
        lanes.getOrPut(lane) { mutableListOf() }.add(retry)
    }

    private fun band(gap:Double)=when {
        abs(gap)<=8 -> 0
        abs(gap)<=32 -> 1
        else -> 2
    }

    // One row per completed DOWN..UP. A held gesture may cross zero or
    // span several complete revolutions of a low sensitivity lever.
    fun record(lane:Int,command:Double,response:Double,retry:Int,parts:Int=1,
               gap:Double=.0,remaining:Double=.0,elapsed:Long=0):Boolean {
        if (fit==false || parts !in 1..12 || fit==true && elapsed !in 1..6000) return false
        val gain=response/command
        val maxResponse=if (parts==1) 90.0 else 180.0
        val maxPart=if(measuredDrillGeometry && lane==31270 && fit==true)72.0 else 56.0
        if (abs(command) !in 4.0..maxPart*parts || abs(response) !in .35..maxResponse ||
            abs(gain) !in .01..2.0 || retry !in 0..3) return false
        if (rows.length()>=16) {
            val old=rows.getJSONArray(0).getInt(0)
            lanes[old]?.removeAt(0)
            rows.remove(0)
        }
        apply(lane,gain,retry)
        val row=JSONArray().put(lane).put(gain.rounded()).put(retry)
        if (fit==true) row.put(band(gap)).put(elapsed).put(if (abs(remaining)<=PoolAutoAim.TOLERANCE) 1 else 0)
        rows.put(row)
        if (!profiles.has(key) && profiles.length()>=4) profiles.remove(profiles.keys().next())
        profiles.put(key,rows)
        state.put("swipes_v1",profiles)
        dirty=true
        return true
    }

    fun saved() { dirty=false }

    fun gain():Double? {
        if (gains.size<3) return null
        val median=gains.sorted()[gains.size/2]
        val support=gains.filter { abs(it-median)<=.35*abs(median) }
        if (support.size<3 || support.size*2<=gains.size) return null
        return support.average()
    }

    // Jan 1 real WP 1.1.4 clip: six scored first segments in this exact
    // geometry measured median gain ~1.02; use conservative .98 until
    // actual feedback displaces it. Never add a record or claim precision.
    private val measuredDrillGeometry get()=drillSeed && fit!=null && key=="1280x720/1024x576/24"
    fun initialDrillGain():Double?=if (measuredDrillGeometry && gains.isEmpty()) .98 else null

    /** Real-session responses differ with lever/direction. Do not pool
     * a slow lane with a fast one when selecting the first turn. */
    fun drillLaneGain(lane:Int):Double? {
        if(!drillSeed) return null
        val values=(0 until rows.length()).mapNotNull { i ->
            val row=rows.getJSONArray(i)
            row.optDouble(1).takeIf { row.optInt(0)==lane && abs(it) in .01..2.0 }
        }
        if(values.size>=3) {
            val median=values.sorted()[values.size/2]
            val close=values.filter { abs(it-median)<=.45*abs(median) }
            if(close.size>=3 && close.size*2>values.size) return close.average()
        }
        // A weak prior from the real 1.1.6 clip, only the matching
        // screen geometry and only before any local lane observation.
        if(values.isNotEmpty() || !measuredDrillGeometry || gains.any{it<0}) return null
        // Lanes 31180/31090 retain 4/3 real earlier observations; lane
        // 31270 now uses the recovered 12 long-range sample median.
        // A different local lane does not
        // invalidate this one, but a reversed device direction does.
        return when(lane) { 31180 -> .572255; 31090 -> 1.14662; 31270 -> .95792; else -> null }
    }

    /** Recovered real profile: 12 long-range samples on lane 31270
     * succeeded, median .95792, range .86865..1.03074. The wider arc
     * requires matching local evidence; a default seed alone cannot enable it.
     * Rows store gap-band, not the number of held segments. */
    fun longDrillGain(lane:Int):Double? {
        if(!measuredDrillGeometry || lane!=31270)return null
        val values=(0 until rows.length()).mapNotNull{i->
            val row=rows.getJSONArray(i)
            row.optDouble(1).takeIf{row.optInt(0)==lane && row.optInt(3,-1)==2 && row.optInt(5)==1 && abs(it) in .01..2.0}
        }
        if(values.size<4)return null
        val sorted=values.sorted()
        val median=(sorted[(sorted.size-1)/2]+sorted[sorted.size/2])/2
        if(median !in .75..1.20)return null
        val close=values.count{abs(it/median-1)<=.18}
        if(close*4<values.size*3 || values.takeLast(3).any{abs(it/median-1)>.18})return null
        // An opposite or inconsistent new measurement immediately disables
        // the long command even if older successful samples remain.
        val latest=(0 until rows.length()).map{rows.getJSONArray(it)}.lastOrNull{it.optInt(0)==lane} ?: return null
        val lastGain=latest.optDouble(1)
        if(latest.optInt(5)!=1 || !lastGain.isFinite() || abs(lastGain/median-1)>.18)return null
        return median
    }

    fun preference(lane:Int)=(lanes[lane]?.size ?: 0).takeIf { it>=2 } ?: 0

    // Use a near-full first turn only on a stable TRAIN calibration.
    // A single contrary sample immediately disables this shortcut.
    fun precise(gain:Double)=fit!=null && gains.size>=3 && gains.takeLast(3).all { abs(it/gain-1)<=.015 }

    // Within the same angular range, prefer reaching tolerance without
    // another touch. For similar success rates prefer faster responses.
    fun rank(lane:Int,gap:Double):Double {
        if (fit==null) return preference(lane).toDouble()
        var n=0
        var hits=0
        var ms=0
        for (i in 0 until rows.length()) {
            val row=rows.getJSONArray(i)
            if (row.getInt(0)!=lane || row.optInt(3,-1)!=band(gap)) continue
            n++
            hits+=row.getInt(5)
            ms+=row.getInt(4)
        }
        if (n<2) return if(measuredDrillGeometry && lane==31270 && gains.isEmpty()) .01 else .0
        return (hits*2.0-n-ms/12000.0)/n
    }

    // Carry over a longer hold only when it repeatedly worked here.
    fun hold(lane:Int):Int {
        val recent=lanes[lane]?.takeLast(2) ?: return 0
        return if (recent.size==2 && recent.first()==recent.last()) recent.first() else 0
    }
}
