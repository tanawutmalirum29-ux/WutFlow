package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.abs

/** A cue placement is a proposal until two fresh observations independently
 * agree with it. Never restore a gesture, screen or pending shot from disk. */
internal class GridSession(load:()->GridBook,private val save:(JSONObject,JSONObject)->Unit) {
    val book by lazy(load)
    private val guard=PoolTurnGuard()
    var board:BoardSurvey?=null
        private set
    var tools:StudyTools?=null
        private set
    var signal=PoolTurnGuard.Signal.UNKNOWN
        private set
    private var observedAt=Long.MIN_VALUE
    private var candidate:BoardSurvey?=null
    private var consecutive=0
    private var observed:Detection?=null
    private var attempt=0
    var goal:GridGoal?=null
        private set
    var issued:Long?=null
    var placed:V?=null
    var start=0L
    private var fired:Trial?=null
    private data class Trial(val goal:GridGoal,val board:BoardSurvey,val plan:PowerPlan)
    private fun matches(t:Bounds,b:Bounds)=abs(t.l-b.l)<=3 && abs(t.r-b.r)<=3 &&
        abs(t.t-b.t)<=3 && abs(t.b-b.b)<=3

    /** Run on the current clean frame, before restoring the route overlay.
     * UNKNOWN by itself is never evidence that this is an editor. */
    fun inspect(image:Pixels,d:Detection?,survey:BoardSurvey?,at:Long) {
        val previous=candidate
        val count=if(at-observedAt in 1..500)consecutive else 0
        candidate=null
        consecutive=0
        observedAt=at
        observed=d
        signal=guard.observe(image,d?.table,at)
        tools=null
        if(d==null || signal!=PoolTurnGuard.Signal.UNKNOWN || !d.positionsOnly || !d.ready ||
            d.balls.size!=1 || d.balls.single().number!=0 || d.balls.single().remembered ||
            d.ui.prohibited!=null || PoolMouths.read(d.pockets)?.recessed!=true)return
        tools=StudyTools.read(image,d.table) ?: return
        if(board?.let{!matches(it.table,d.table) || it.width!=image.w || it.height!=image.h}==true) {
            board=null
            reset()
        }
        if(board?.complete==true)return
        if(survey==null || !survey.supportsLab || survey.table!=d.table ||
            survey.width!=image.w || survey.height!=image.h)return
        if(survey.complete) {
            board=survey
            return
        }
        candidate=survey
        val same=previous!=null && previous.width==survey.width && previous.height==survey.height &&
            matches(previous.table,survey.table) &&
            previous.columns.indices.all{abs(previous.columns[it]-survey.columns[it])<=.01} &&
            previous.rows.indices.all{abs(previous.rows[it]-survey.rows[it])<=.01} &&
            previous.pockets.indices.all{(previous.pockets[it]-survey.pockets[it]).length()<=.012}
        consecutive=if(same)minOf(3,count+1) else 1
        if(consecutive==3)board=survey
    }
    fun verified(d:Detection?,at:Long)=d!=null && d===observed && observedAt==at && tools!=null &&
        board!=null && (board?.complete==true || consecutive==3)
    fun select(cue:Reading,at:Long,model:Model?=null):GridGoal? {
        if(goal==null) {
            goal=book.choose(requireNotNull(board),cue.radius,attempt,model)
            start=at
        }
        return goal
    }
    fun reset(success:Boolean=false) {
        attempt=if(success)0 else attempt+1
        goal=null
        issued=null
        placed=null
        fired=null
    }
    fun arm(plan:PowerPlan) {
        fired=Trial(requireNotNull(goal),requireNotNull(board),plan)
    }
    fun permits(action:LabAction.Edit):Boolean {
        val cue=action.before.balls.singleOrNull() ?: return false
        val b=action.before.table
        return action.kind==TableEdit.CUE && action.layout.drill==StudyDrill.SOLO &&
            verified(action.before,action.time) && action.tools==tools && action.layout.cue==goal?.point &&
            action.path.from==b.onScreen(cue.center) && action.path.to==b.onScreen(action.layout.cue)
    }

    private fun read(o:JSONObject,t:Trial):GridRun? {
        val a=o.optJSONObject("power_action") ?: return null
        val pct=a.optDouble("measured_pct")
        val angle=a.optDouble("aim_deg")
        if(o.optString("source")!="observation" || o.optString("stop_basis")!="LEFT_CONTROL" ||
            o.optString("failed_cases")!="none" || a.optString("status")!="MEASURED" ||
            a.optInt("samples")<2 || a.optInt("target_pct")!=t.goal.percent || pct !in 10.0..100.0 ||
            t.plan.angle!=angle || t.plan.frame.ui.spin!=V.ZERO ||
            o.optJSONObject("stroke")?.optBoolean("cue_continuous")!=true)return null
        fun white(name:String):V? {
            val list=o.optJSONObject(name)?.optJSONArray("balls") ?: return null
            if(list.length()!=1)return null
            val b=list.getJSONArray(0)
            if(b.getInt(0)!=0 || b.getDouble(4)<.74)return null
            return V(b.getDouble(1)*2,b.getDouble(2))
        }
        val origin=white("observations") ?: return null
        val stop=white("actual_results") ?: return null
        val cue=t.plan.frame.balls.single()
        if((origin-cue.center).length()>.012 || (origin-t.goal.point).length()>.025)return null
        val path=o.getJSONArray("trajectories")
        val measured=List(path.length()){i->
            val s=path.getJSONArray(i)
            require(s.getInt(1)==0)
            GridPoint(s.getInt(0),V(s.getDouble(2)*2,s.getDouble(3)))
        }
        val run=GridRun(measured,cue.radius,t.board.pockets,Shot(angle,pct/100),parseModel(o.getJSONObject("model_versions")))
        if((run.origin-origin).length()>.002 || (run.stop-stop).length()>.002 ||
            run.speed<.04 || gridAngle(angle,run.heading)>5.0)return null
        return run
    }

    fun finish(o:JSONObject):Boolean {
        val t=fired ?: return false
        fired=null
        val run=runCatching{read(o,t)}.getOrNull() ?: return false
        val base=GridReplay(run,GridFit())
        val current=GridReplay(run,book.fit)
        val validation=book.validation
        val summary=JSONObject().put("revision",current.fit.revision).put("validation",validation)
            .put("origin",run.origin.xy()).put("target",t.goal.point.xy()).put("angle",run.shot.angle)
            .put("power",run.shot.power*100).put("before",base.metrics()).put("after",current.metrics())
        o.put("grid_result",summary).put("grid_path",current.excerpt())
            .put("survey_start_cell",t.board.cell(run.origin))
        book.record(t.board,base,current)
        val next=book.choose(t.board,run.radius,model=run.model)
        book.state.put("next",next?.let{"ถัดไป "+it.label()})
        val item=JSONObject().put("id",o.getString("id")).put("time_ms",o.getLong("time_ms"))
            .put("app_version",o.getString("app_version")).put("board",t.board.json())
            .put("summary",summary).put("power_action",o.getJSONObject("power_action"))
            .put("observed",run.observed()).put("before",base.json()).put("after",current.json())
        save(book.state,item)
        return true
    }
}
