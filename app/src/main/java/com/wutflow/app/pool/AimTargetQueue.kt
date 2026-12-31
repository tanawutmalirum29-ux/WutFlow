package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject

/** Explicitly nominated stationary practice targets. The queue never taps
 * the game, never substitutes a different disk and never authorizes shots. */
internal class AimTargetQueue {
    class Target(val reading:Reading) {
        val mastery=AimMastery()
        var deferred=0
        var locked=0
        var aligned=0
        var failed=0
        var cancelled=0
        val rounds get()=locked+aligned+failed+cancelled
        val complete get()=mastery.complete
        fun record(status:String) {
            when(status) {
                "LOCKED" -> locked++
                "ALIGNED" -> aligned++
                "FAILED" -> failed++
                "CANCELLED" -> cancelled++
            }
        }
    }
    private val entries=mutableListOf<Target>()
    val targets:List<Target> get()=entries
    var active:Int?=null
        private set
    private var cursor=0
    val complete get()=entries.isNotEmpty() && entries.all{it.complete}
    val label get()="ลูก ${active?.plus(1) ?: "–"}/${entries.size} • ผ่าน ${entries.count{it.complete}}"
    fun toggle(reading:Reading) {
        if(reading.number==0 || reading.remembered)return
        val existing=entries.indexOfFirst{(it.reading.center-reading.center).length()<reading.radius*.6}
        if(existing>=0)entries.removeAt(existing) else if(entries.size<15)entries.add(Target(reading))
    }
    fun clearSelection() { entries.clear();active=null;cursor=0 }
    fun match(d:Detection,target:Target):Int? {
        val old=target.reading
        return matchingDisk(d,old)?.takeIf { i ->
            val seen=d.balls[i]
            !seen.remembered && seen.number!=0 &&
                (old.number==null || seen.number==null || old.number==seen.number) &&
                (old.tint==null || seen.tint==null || old.tint==seen.tint)
        }
    }
    /** Try later unfinished targets first; blocked targets stay in the queue. */
    fun next(d:Detection):Pair<Int,Int>? {
        if(entries.isEmpty())return null
        for(step in entries.indices) {
            val i=(cursor+step)%entries.size
            val entry=entries[i]
            if(entry.complete)continue
            val disk=match(d,entry) ?: continue
            if(AimDrill.centre(d,disk,allowBlocked=true)==null)continue
            active=i
            cursor=(i+1)%entries.size
            return i to disk
        }
        return null
    }
    fun defer() {
        active?.let{entries[it].deferred++}
        active=null
    }
    fun advance(){active=null}
    fun json()=JSONArray(entries.mapIndexed{i,t->JSONObject()
        .put("slot",i+1).put("rounds",t.rounds)
        .put("locked",t.locked).put("aligned",t.aligned).put("failed",t.failed).put("cancelled",t.cancelled)
        .put("deferred",t.deferred).put("proof_sets",t.mastery.streak).put("mastered",t.complete)})
    fun bands():JSONArray {
        val snapshots=entries.map{it.mastery.statistics()}
        return JSONArray((0 until 36).map{band->JSONArray((0 until 4).map{col->
            snapshots.sumOf{it.getJSONArray(band).getLong(col)}
        })})
    }
}
