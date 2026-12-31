package com.wutflow.app.pool

import org.json.JSONObject

/** Preserve independent visible counts without inventing ball identities.
 * A drop in outline count is evidence, not proof of a pot. In particular,
 * a ball may be travelling in the gutter and the settled tray unreadable. */
internal object PoolPositionalOutcome {
    fun read(before:Detection,after:JSONObject):JSONObject {
        val balls=after.optJSONArray("balls")
        val end=balls?.length()
        val trayBefore=before.surround.tray
        val trayAfter=after.optInt("tray",-1).takeIf { it in 0..15 }
        val rightAfter=after.optInt("group_right",-1).takeIf { it in 0..7 }
        val leftAfter=after.optInt("group_left",-1).takeIf { it in 0..7 }
        val visible=before.balls.count { !it.remembered }
        val missing=end?.let { visible-it }
        val cueVisible=balls!=null && (0 until balls.length()).count {
            balls.getJSONArray(it).optInt(0,-1)==0 &&
                balls.getJSONArray(it).optDouble(4,0.0)>=.74
        }==1
        val consistent=missing!=null && missing>0 && cueVisible &&
            after.optJSONArray("holes")?.length()==6 && before.pockets.size==6 &&
            trayBefore!=null && trayAfter!=null &&
            visible+trayBefore==16 && requireNotNull(end)+trayAfter==16 &&
            trayAfter-trayBefore==missing
        return JSONObject().put("before_count",visible).put("after_count",end)
            .put("count_decrease",missing).put("cue_visible",cueVisible)
            .put("tray_before",trayBefore).put("tray_after",trayAfter)
            .put("group_left_before",before.surround.leftGroup).put("group_left_after",leftAfter)
            .put("group_right_before",before.surround.rightGroup).put("group_right_after",rightAfter)
            .put("evidence",when {
                consistent -> "TRAY_CORROBORATED"
                missing!=null && missing>0 -> "COUNT_DECREASE_UNCONFIRMED"
                else -> "NO_CONFIRMED_POT"
            })
            .put("corroborated_count",if (consistent) missing else JSONObject.NULL)
        // Never set potted IDs or allow an uncertain positional shot to train.
    }
}
