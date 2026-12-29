package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** A short silent review of a batch, rendered from measured/simulated points
 * only. Each event starts at its matching t_ms in the shared video trace. */
internal class ReplayFrames(text: String) {
    private val trace=JSONObject(text)
    private val events=trace.getJSONArray("events")
    init {
        require(trace.getJSONObject("settings").getString("game_id")=="pool")
        require(events.length() in 1..12)
    }
    companion object {
        const val FPS=8
        const val PER_EVENT=PoolData.REPLAY_MS*FPS/1000
        const val HEIGHT=160
        const val WIDTH=288
    }
    val count=events.length()*PER_EVENT

    fun frame(index: Int): Pixels {
        val record=events.getJSONObject(index/PER_EVENT).getJSONObject("data")
        val sequence=record.getJSONArray("trajectories")
        val step=index%PER_EVENT
        val simulated=record.getString("source")=="simulator"
        val shots=if (simulated) sequence.length() else 1
        val span=PER_EVENT/shots
        val result=if (simulated) sequence.getJSONObject(step/span).getJSONObject("actual_results") else null
        val path=result?.getJSONArray("path") ?: sequence
        val end=path.getJSONArray(path.length()-1).getInt(0)
        val time=end*(step%span)/(span-1)
        val balls=mutableMapOf<Int,Ball>()
        for (i in 0 until path.length()) {
            val p=path.getJSONArray(i)
            if (p.getInt(0)>time) break
            val id=p.getInt(1)
            balls[id]=Ball(id,V(p.getDouble(2)*2,p.getDouble(3)))
        }
        val events=result?.getJSONArray("events") ?: JSONArray()
        for (i in 0 until events.length()) {
            val e=events.getJSONArray(i)
            if (e.getInt(0)<=time && e.getInt(1)==Impact.POCKET.ordinal) balls.remove(e.getInt(2))
        }
        if (!simulated && time==end) {
            val down=record.getJSONArray("potted")
            for (i in 0 until down.length()) balls.remove(down.getInt(i))
        }
        return PracticeTable.render(balls.values.toList(),128)
    }
}
