package com.wutflow.app.pool

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.OutputStream

/** Local, user-selected data export. Stream a shot at a time, without media,
 * gesture paths, tokens, unrelated practice or held-out exam observations. */
internal object SoloExport {
    private fun JSONObject.pick(vararg fields:String)=JSONObject().also { row ->
        for (key in fields) if (has(key)) row.put(key,get(key))
    }

    fun row(run:String,phase:String,before:JSONObject,after:JSONObject?):JSONObject {
        require(before.getJSONObject("layout").getString("drill")=="SOLO")
        val input=before.pick("shot_id","utc_ms","partition","paired_with","layout","shooter","weights",
            "opponent","manual_solo","locked_pct","solo_reference","release_prior_h_s","target_pct","goal_deg","height_px","cue_stop","candidate_stop","baseline_stop","unsafe")
        input.put("start",cueAt(before.optJSONObject("observations"))?.xy())
        input.put("predicted_events",before.optJSONObject("prediction")?.optJSONArray("events"))
        val result=after?.pick("reason","topics","solo_valid","solo_endpoint","replay_measured","measured_pct","power_delta_pp","angle_delta_deg",
            "actual_stop","error_h","error_px","candidate_error_h","baseline_error_h","stroke","speed_h_s",
            "signals","samples","cue_key","events","gaps_ms","truncated_or_gap","moving_ms",
            "scratch","foul","settled","success","fingerprint","progress")
        result?.put("control",after?.optJSONObject("power_action")?.pick("status","samples","frame_ms","hold_ms"))
        result?.put("release",after?.optJSONObject("release")?.pick("aim_deg","spin","power","pull"))
        return JSONObject().put("schema",1).put("game_id","pool").put("role","TRAIN").put("run",run)
            .put("phase",phase).put("before",input).put("after",result ?: JSONObject.NULL)
    }

    fun write(db:SQLiteDatabase,stream:OutputStream):Int {
        var count=0
        val writer=stream.bufferedWriter(Charsets.UTF_8)
        db.rawQuery("""SELECT r.id,a.phase,a.hypothesis,a.result FROM sl_action a JOIN sl_run r ON a.run=r.id
            WHERE r.role='TRAIN' AND r.spec LIKE '%"drill":"SOLO"%' AND a.kind='SHOT' AND a.sent=1
            ORDER BY a.rowid""",null).use { c ->
            while (c.moveToNext()) {
                val before=JSONObject(c.getString(2))
                val after=if (c.isNull(3)) null else JSONObject(c.getString(3))
                writer.write(row(c.getString(0),c.getString(1),before,after).toString())
                writer.newLine()
                count++
            }
        }
        writer.flush()
        return count
    }
}
