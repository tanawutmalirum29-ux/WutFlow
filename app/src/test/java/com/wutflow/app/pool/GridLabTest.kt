package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic control and numerical unit fixtures. These never enter app assets. */
class GridLabTest {
    private val table=Bounds(122,136,902,526)
    private val holes=listOf(V(-.02,-.02),V(1.0,-.038),V(2.02,-.02),
        V(-.02,1.02),V(1.0,1.038),V(2.02,1.02))
    private val slot=Bounds(39,195,43,474)
    private val idle=GaugeSample(slot,slot.t,true,null)
    private val screen=LabScreen(1024,576,1024,576)
    private val board=BoardSurvey(table,holes,List(18){SurveyDiamond(0,it,V.ZERO)},
        List(9){it*.25},List(5){it*.25},1024,576)
    private val model=PoolCourse.baseline
    private fun frame(point:V=V(.55,.5),angle:Double=0.0,ring:V?=null)=Detection(table,holes,
        listOf(Reading(0,point,.0295,.97)),Indicators(angle,angle,ring,spin=V.ZERO,meter=slot,pull=.0),
        positionsOnly=true)
    private val book=GridBook()
    private val rows=mutableListOf<JSONObject>()
    private val grid=GridSession({book}){_,o->rows+=o}
    private val power=PowerPractice(100,100,solo=true)
    private val dataset=object:PoolAutoDataset {
        override fun memory():PoolExperiment=error("normal play")
        override fun begin(trial:LabTrial,pixels:Pixels):Unit=error("normal play")
        override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment):Unit=error("normal play")
    }
    private val lab=PoolAutoPlay(LabSettings(untimed=true,cap=100),dataset,power,grid=grid)
    private var time=1000L
    private val editor=StudyDrillTest().editor()
    private fun step(d:Detection?=frame(),image:Pixels=editor,survey:BoardSurvey?=board):LabAction? {
        time+=90
        grid.inspect(image,d,survey,time)
        power.frame(d,idle,true,false,time,time,1024,576,1024,576,PowerHistory(),null,null){error("untracked")}
        return lab.frame(image,screen,time,d,true,true,false,model,PullHistory(),PoolExpertModel())
    }
    private fun next(d:Detection=frame()):LabAction? {
        repeat(30) { step(d)?.let{return it} }
        return null
    }

    @Test fun requiresPositiveEditorCompleteSurveyAndNoMatchClock() {
        val other=Pixels(1024,576,IntArray(1024*576))
        repeat(5){assertNull(step(image=other))}
        repeat(5){assertNull(step(survey=board.copy(diamonds=board.diamonds.drop(1))))}
        val timed=StudyDrillTest().editor()
        val clock=PoolTestClock()
        repeat(5){clock.draw(timed);assertNull(step(image=timed))}
        clock.left=false
        repeat(5){clock.draw(timed);assertNull(step(image=timed))}
        repeat(5){assertNull(step(frame().copy(balls=frame().balls+Reading(1,V(.8,.5),.03,.99))))}
        assertNull(step(null))
        val edit=next() as LabAction.Edit
        assertEquals(TableEdit.CUE,edit.kind)
        assertTrue(grid.permits(edit))
        lab.stop("หยุด",LabStop.USER)
        assertFalse(lab.claim(edit,time))
        assertNull(next())
        assertEquals(0,book.count)
    }

    @Test fun coveredTopNeedsThreeFreshSurveysAndNeverFabricatesMissingMarks() {
        // Measured 1.2.15 markers, with the existing test editor and cue.
        val partial=board.copy(diamonds=listOf(
            SurveyDiamond(1,1,V(220.56250,554.62500)),
            SurveyDiamond(1,2,V(317.81250,554.62500)),
            SurveyDiamond(1,3,V(415.06250,554.68750)),
            SurveyDiamond(1,5,V(607.88235,554.58824)),
            SurveyDiamond(1,6,V(704.88235,554.82353)),
            SurveyDiamond(1,7,V(802.18750,554.62500)),
            SurveyDiamond(2,1,V(92.00000,233.00000)),
            SurveyDiamond(2,2,V(92.11765,330.23529)),
            SurveyDiamond(2,3,V(92.05882,427.41176)),
            SurveyDiamond(3,1,V(930.75000,233.81250)),
            SurveyDiamond(3,2,V(930.75000,330.81250)),
            SurveyDiamond(3,3,V(930.88235,427.82353))))
        assertFalse(partial.complete)
        assertTrue(partial.supportsLab)
        assertEquals(12,partial.json().getInt("measured_count"))
        val missing=partial.copy(diamonds=partial.diamonds.dropLast(1))
        val bad=partial.copy(diamonds=partial.diamonds.dropLast(1)+SurveyDiamond(3,3,V(930.0,310.0)))
        repeat(4){assertNull(step(survey=bad))}
        repeat(2){assertNull(step(survey=partial))}
        assertNull(step(survey=missing))
        repeat(2){assertNull(step(survey=partial))}
        assertNull(grid.board)
        val edit=(1..10).firstNotNullOfOrNull { step(survey=partial) } as LabAction.Edit
        assertTrue(grid.permits(edit))
        assertFalse(requireNotNull(grid.board).complete)
        assertNull(step(survey=missing))
        assertFalse(grid.permits(edit))
        val run=GridRun(List(10){GridPoint(it*100,V(.41+it*.008,.55))},.0295,holes,Shot(.0,.25),model)
        book.record(partial,GridReplay(run,GridFit()),GridReplay(run,book.fit))
        assertEquals(1,book.count)
    }

    @Test fun failedPlacementReplansAndVerifiesRealCueAndHeadingBeforeShoot() {
        val first=next() as LabAction.Edit
        assertTrue(lab.claim(first,time))
        lab.delivered(true,time)
        val second=next() as LabAction.Edit
        assertNotEquals(first.layout.cue,second.layout.cue)
        assertTrue(lab.claim(second,time))
        lab.delivered(true,time)
        val goal=requireNotNull(grid.goal)
        val point=goal.point+V(.002,.001)
        val actual=frame(point,goal.angle(point),goal.rim)
        val shoot=next(actual) as LabAction.Shoot
        assertEquals(point,shoot.plan.frame.balls.single().center)
        assertEquals(goal.percent,shoot.plan.target)
        assertEquals(goal.angle(point),shoot.plan.angle!!,.001)
        assertTrue(lab.claim(shoot,time))
        lab.delivered(true,time)
        assertNull(next(actual))
        assertFalse(lab.complete(JSONObject().put("power_action",JSONObject().put("status","MISSED"))))
        assertTrue(lab.running)
        assertTrue(rows.isEmpty())
    }

    @Test fun noPixelOrTimeoutBasedSuccessfulStop() {
        val tracker=PoolTracker("1.2.15",model,positionsOnly=true,leftControlRestOnly=true,gridTraining=true)
        fun feed(x:Double,gauge:GaugeSample?):JSONObject? {
            time+=90
            return tracker.observe(frame(V(x,.5)),time,time,1024,576,gauge)
        }
        repeat(6){assertNull(feed(.3,idle))}
        tracker.automaticStrokeExpected=true
        repeat(25){assertNull(feed(.39,null));assertTrue(tracker.moving)}
        assertNull(feed(.4,idle))
        assertNull(feed(.42,null))
        assertNull(feed(.44,idle))
        val record=requireNotNull(feed(.46,idle))
        assertTrue(tracker.settledResult)
        assertEquals("LEFT_CONTROL",record.getString("stop_basis"))
    }

    @Test fun incompleteOrPredictedDataCannotChangeBook() {
        val cue=frame().balls.single()
        grid.inspect(editor,frame(),board,time)
        val goal=requireNotNull(grid.select(cue,time))
        val angle=goal.angle(goal.point)
        val d=frame(goal.point,angle,goal.rim)
        val plan=PowerPlan(goal.percent,1024,576,1024,576,41,195,245,600,300,100,100,false,angle,d,idle,time)
        val action=plan.json().put("measured_pct",goal.percent+.35).put("samples",3).put("status","MEASURED")
        val path=List(9){i->Sample(100*i,0,goal.point+V.direction(angle)*(.025*i),V.ZERO)}
        val o=PoolData.base("1.2.15",model,"observation",1024,576,time)
            .put("power_action",action).put("failed_cases","none")
            .put("stroke",JSONObject().put("cue_continuous",true))
            .put("observations",PoolData.detection(d,1024,576))
            .put("forecast",JSONObject().put("end","must never be read"))
            .put("actual_results",PoolData.detection(frame(path.last().p),1024,576))
            .put("trajectories",JSONArray(path.map{it.json()}))
        fun submit():Boolean {grid.arm(plan);return grid.finish(o)}
        assertFalse(submit())
        o.put("stop_basis","LEFT_CONTROL")
        action.put("samples",1)
        assertFalse(submit())
        action.put("samples",3)
        o.put("failed_cases","uncertain")
        assertFalse(submit())
        o.put("failed_cases","none")
        assertEquals(0,book.count)
        assertTrue(submit())
        assertFalse(grid.finish(o))
        val item=rows.single()
        assertEquals((goal.percent+.35)/100,item.getJSONObject("observed").getJSONArray("input").getDouble(1),.00001)
        assertEquals(9,item.getJSONObject("after").getJSONArray("errors_h").length())
        assertTrue(item.getJSONObject("before").has("trace"))
        assertEquals(1,GridBook(JSONObject(book.state.toString())).count)
    }

    @Test fun adaptiveRegionsAndShadowShotsDoNotLeakIntoTraining() {
        val path=List(10){GridPoint(100*it,V(.41+it*.008,.55))}
        val run=GridRun(path,.0295,holes,Shot(.0,.25),model)
        val base=GridReplay(run,GridFit())
        repeat(4){book.record(board,base,GridReplay(run,book.fit))}
        assertEquals(setOf("B3"),book.refined)
        assertTrue(book.validation)
        val before=book.fit
        book.record(board,base,GridReplay(run,book.fit))
        assertEquals(before,book.fit)
        assertTrue(book.report().contains("ทดสอบสด 1"))
        assertFalse(book.done)
        assertNull(book.choose(board.copy(diamonds=emptyList()),.0295))
        val goals=List(12){requireNotNull(book.choose(board,.0295,it))}
        assertTrue(goals.map{it.percent}.distinct().size>2)
        assertTrue(goals.any{it.percent%25!=0})
        assertTrue(goals.all{it.zone.take(2)==board.cell(it.point)})
    }

    @Test fun simulationCanSweepThousandsWithoutCreditingCoverage() {
        val before=book.state.toString()
        repeat(2000){i->
            val spin=if(i%2==0)V.ZERO else V(.1,-.2)
            val trace=GridFit().simulate(listOf(Ball(0,V(.46,.51),.0295),Ball(1,V(.85,.5),.0295)),
                Shot((i*137.5)%360,(10+i%91)*.01,spin),model,holes=holes,recordPath=false)
            assertTrue(trace.end.all{it.p.x.isFinite() && it.p.y.isFinite()})
        }
        assertEquals(before,book.state.toString())
    }
}
