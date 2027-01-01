package com.wutflow.app.pool

import com.wutflow.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/** GameRecording owns the MP4, exactly as WF. This object owns diagnostics
 * only. Sample times are elapsed offsets into the recording, not encoded
 * frame numbers, since one virtual display alternates its output surface. */
internal class PoolSessionTrace(private val store:PoolStore,private val settings:JSONObject,private val model:Model?=null,
                                private val study:LearningSession?=null,private val drill:AimDrill?=null) {
    private val trace=PoolClipTrace(study?.loop!=null || drill!=null)
    private var item:JSONObject?=null
    val isStarted get()=item!=null
    private var start:Long?=null
    private var index=0L
    private var last=0L
    @Volatile var events:WpEventLog?=null
        private set
    fun started(tick:Long,wall:Long,w:Int,h:Int,promoted:PracticeVersion?=null) {
        if(item!=null)return
        start=tick
        val id=studyId()
        study?.recordingStarted(id,tick)
        if (study?.run?.drill==StudyDrill.SOLO) settings.put("training_drill","SOLO")
        promoted?.let { settings.put("practice_winner",it.json()) }
        item=PoolData.base(BuildConfig.VERSION_NAME,promoted?.model ?: model ?: store.model(),"screen",w,h,wall)
            .put("usable",false).put("failed_cases","uncertain")
            .put("session_id",id).put("part",0)
            .put("session_ms",0).put("first_frame",0).put("capture_settings",settings)
            .put("video_clock","surface_elapsed")
        if (drill==null && study==null && !settings.has("lab") && !settings.optBoolean("board_survey_enabled"))
            events=WpEventLog(tick)
    }
    fun boardSurvey(grid:BoardSurvey) {
        val old=settings.optJSONObject("board_survey")
        if(grid.replaces(old))settings.put("board_survey",grid.json())
    }
    fun append(f:Pixels,tick:Long,d:Detection?,audit:FrameAudit,decision:JSONObject?) {
        val start=start ?: return
        val relative=if(index==0L) 0L else maxOf(last+1,tick-start)
        val reading=d?.let { PoolData.detection(it,f.w,f.h) } ?: JSONObject.NULL
        events?.notice(tick,"VISION",audit.issue.label,audit.issue.name)
        val box=audit.box
        val diagnostic=JSONArray().put(audit.issue.name).put(audit.mask).put(audit.candidates)
            .put(if(box==null) JSONObject.NULL else JSONArray(listOf(box.l,box.t,box.r,box.b)))
        trace.frame(index++,relative,reading,diagnostic,decision)
        last=relative
    }
    fun shot(record:JSONObject) {
        if(item==null)return
        trace.shot(record,last)
        events?.result(last,record)
    }
    fun mark(frame:Long,kind:String,point:V?) {
        if(frame !in 0L until index || kind !in listOf("MATCH","CUE","TARGET","POINT") ||
            (point==null)!=(kind=="MATCH"))return
        if(point!=null && (point.x !in 0.0..2.0 || point.y !in 0.0..1.0))return
        trace.review(JSONObject().put("frame",frame).put("kind",kind).put("point",point?.xy()))
    }
    fun finish(stop:LabStop?=null,play:PoolPlayTrace?=null,recordingEndReason:String?=null):String?=item?.let {
        val data=trace.finish(it,stop,events).put("encode_ms",0).put("lab_control",play?.finish())
            .put("report_sampling","shared surface recording; diagnostics sampled on elapsed clock")
            .put("recording_end_reason",recordingEndReason)
        drill?.let {
            data.put("aim_drill",it.report(data.getString("session_id")))
            AimDrill.verify(data)
        }
        study?.recordingReport()?.let { report ->
            PracticeClip.verify(data.getString("session_id"),report)
            data.put("training",report)
        }
        PoolData.replayTrace(listOf(data)).decodeToString()
    }
}
