package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Migration payload fixtures only, not learned samples or real game claims. */
class AimProfileReportTest {
    @Test fun retainedCoverageAndLocalCalibrationSurviveWithoutImagesOrInventedAttempts() {
        val row=JSONObject().put("attempts",123).put("success",118).put("mean_ms",2900)
            .put("mean_drags",1.1).put("mean_px",140.0).put("recent_failure",.04)
            .put("errors",118).put("mean_error_deg",.09)
        val mem=JSONObject().put("coverage_v2",JSONObject().put("BALL",JSONObject().put("3",row)))
            .put("swipes_v1",JSONObject().put("1280x720/1024x576/24",JSONArray().put(JSONArray(listOf(31270,.97414,0,1,900,1)))))
            .put("last",JSONObject().put("round",123).put("status","LOCKED").put("drags",1).put("cue",JSONArray(listOf(1,2))))
            .put("image","must not export")
        val id="e1111111-2222-4333-8444-555555555555"
        val report=requireNotNull(AimProfileReport.snapshot(mem,id,"1.2.1","1.0.0"))
        assertEquals(123,report.getJSONObject("coverage_v2").getJSONObject("BALL").getJSONObject("3").getInt("attempts"))
        assertFalse(report.has("image"));assertFalse(report.getJSONObject("last").has("cue"))
        assertFalse(report.has("rounds"));assertFalse(report.has("proofs"))
        assertEquals(1,report.getJSONObject("swipes_v1").getJSONArray("1280x720/1024x576/24").length())
        System.getenv("WP_PROFILE_TRACE")?.let{java.io.File(it).writeText(report.toString())}
    }
    @Test fun emptyProfileIsNotUploaded() {
        assertNull(AimProfileReport.snapshot(JSONObject(),"e1111111-2222-4333-8444-555555555555","1.2.1","1.0.0"))
    }
}
