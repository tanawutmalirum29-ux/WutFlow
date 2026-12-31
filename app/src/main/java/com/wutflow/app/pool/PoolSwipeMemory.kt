package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Local feedback only. A lane is an angle relative to the current cue,
 * never a reusable touch coordinate. Keep the last few observations so a
 * change in the game's sensitivity can displace the old calibration. */
internal class PoolSwipeMemory(private val state:JSONObject,screen:LabScreen,height:Int) {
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

    fun record(lane:Int,command:Double,response:Double,retry:Int):Boolean {
        val gain=response/command
        // Tiny changes, silent gestures and jumps are diagnostic only.
        if (abs(command) !in 4.0..56.0 || abs(response) !in .35..90.0 || abs(gain) !in .01..2.0 || retry !in 0..3) return false
        if (rows.length()>=16) {
            val old=rows.getJSONArray(0).getInt(0)
            lanes[old]?.removeAt(0)
            rows.remove(0)
        }
        apply(lane,gain,retry)
        rows.put(JSONArray().put(lane).put(gain.rounded()).put(retry))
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

    fun preference(lane:Int)=(lanes[lane]?.size ?: 0).takeIf { it>=2 } ?: 0

    // Carry over a longer hold only when it repeatedly worked here.
    fun hold(lane:Int):Int {
        val recent=lanes[lane]?.takeLast(2) ?: return 0
        return if (recent.size==2 && recent.first()==recent.last()) recent.first() else 0
    }
}
