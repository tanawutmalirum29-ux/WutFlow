package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StudyDrillTest {
    private val s=LabScreen(1024,576,1024,576)
    private val bounds=Bounds(122,136,902,526)
    private val goal=StudyLayout.choose(StudyDrill.DIRECT,0,false,null)
    private val state=StudyTable(goal)
    private val white=Reading(0,goal.cue,.03,.99)
    private val red=Reading(null,goal.target,.03,.35,tint=3)
    private val gauge=Bounds(39,195,43,474)
    private val d=Detection(bounds,PoolPhysics.pockets,listOf(white,red),
        Indicators(207.0,207.0,V(1.0,.31),spin=V.ZERO,meter=gauge,pull=0.0,spinButton=V(980.0,30.0)),positionsOnly=true)
    private val empty=d.copy(balls=listOf(white))
    private val dark=Pixels(1024,576,IntArray(1024*576))
    internal fun editor(second:Boolean=false):Pixels {
        val rgb=IntArray(s.w*s.h)
        fun paint(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for (i in -w..w) for (j in -h..h) rgb[(y+j)*s.w+x+i]=c
        }
        val blue=0x1657a1
        val red=0xdc1020
        paint(226,72,16,10,if (second) blue else red)
        paint(226,72,6,6,0xffffff)
        if (second) paint(277,72,16,10,red) else paint(176,72,16,10,blue)
        paint(833,72,30,18,0xe48215)
        paint(833,72,12,3,0xffffff)
        paint(906,72,16,8,red)
        paint(906,72,2,2,0xffffff)
        return Pixels(s.w,s.h,rgb)
    }
    private var at=0L
    private val placements=mutableListOf<TableEdit>()
    private fun sample(frame:Detection,p:Pixels=editor(),stable:Boolean=true):LabAction.Edit? {
        at+=150
        return state.observe(p,s,at,frame,stable) { cmd,_ -> placements+=cmd.kind }
    }
    private fun observe(frame:Detection,p:Pixels=editor()):LabAction.Edit? {
        repeat(8) { sample(frame,p)?.let { a -> return a } }
        return null
    }
    @Test fun oneLineStatusShowsOnlyTheCurrentTask() {
        assertEquals("พร้อมช่วยเล็ง",wpStripStatus("พร้อมช่วยเล็ง • พร้อม • เป้า 50%\nอัดคลิปอยู่"))
        assertEquals("รอลูกหยุด",wpStripStatus("รอลูกหยุด • 60% • ฝึก"))
        assertEquals("ตรวจโต๊ะ",wpStripStatus("ตรวจโต๊ะ 2/4"))
        assertEquals("ปรับมุม",wpStripStatus("ปรับมุมครั้งที่ 2 • 43%"))
    }
    @Test fun acceptsEitherPaletteButRejectsUnrelatedControls() {
        assertEquals(1,StudyTools.read(editor(),bounds)?.page)
        assertEquals(2,StudyTools.read(editor(true),bounds)?.page)
        assertNull(StudyTools.read(dark,bounds))
        assertNull(StudyTools.read(editor(),Bounds(210,136,990,526)))
        assertNull(StudyTools.read(editor(),Bounds(122,60,902,450)))
        repeat(8) { assertNull(sample(empty,dark)) }
        repeat(7) { assertNull(sample(empty)) }
        assertNull(sample(empty,stable=false))
        repeat(7) { assertNull(sample(empty)) }
        val edit=requireNotNull(sample(empty))
        assertEquals(TableEdit.ADD,edit.kind)
        assertFalse(state.current(dark,empty))
        assertFalse(state.current(editor(),d))
        assertFalse(state.current(editor(),empty.copy(ui=d.ui.copy(placing=true))))
        assertTrue(state.current(editor(),empty))
    }
    @Test fun autoClearsAddsCorrectsOffsetAndAcceptsOnlyMeasuredLayout() {
        val full=d.copy(balls=d.balls+red.copy(center=V(1.7,.2)))
        val clear=requireNotNull(observe(full))
        assertEquals(TableEdit.CLEAR,clear.kind)
        assertEquals(clear.path.from,clear.path.to)
        val add=requireNotNull(observe(empty))
        assertEquals(TableEdit.ADD,add.kind)
        val offset=V(.021,-.014)
        val wrong=d.copy(balls=listOf(white,red.copy(center=red.center+offset)))
        val fix=requireNotNull(observe(wrong))
        assertEquals(TableEdit.TARGET,fix.kind)
        assertEquals(bounds.onScreen(red.center+offset),fix.path.from)
        assertTrue((bounds.onScreen(red.center-offset)-fix.path.to).length()<.00001)
        assertFalse(state.ready)
        assertNull(observe(d,dark))
        assertTrue(state.ready)
        assertEquals(listOf(TableEdit.CLEAR,TableEdit.ADD,TableEdit.TARGET),placements)
    }
    @Test fun doesNotRepeatClearOrAddIfUnchangedOrTrustPhantomBall() {
        repeat(12) { assertNull(sample(d.copy(balls=listOf(white,red.copy(remembered=true))))) }
        assertFalse(state.ready)
        assertEquals(TableEdit.ADD,observe(empty)?.kind)
        assertNull(observe(empty))
        assertNotNull(state.failure)
        assertNull(observe(d))
        assertFalse(state.ready)
        assertTrue(placements.isEmpty())
    }
    @Test fun movingCueDoesNotGrantPermissionToShootOrInferAPot() {
        val misplaced=empty.copy(balls=listOf(white.copy(center=V(.25,.43))))
        assertEquals(TableEdit.CUE,observe(misplaced)?.kind)
        assertNull(observe(d))
        assertNotNull(state.failure)
        assertFalse(state.ready)
    }
    @Test fun controllerSeparatesSetupFromSoloCushionShotAndIgnoresMissingToolbarOncePlaced() {
        val original=PoolCourse.baseline
        val events=mutableListOf<String>()
        val journal=object:StudyJournal {
            override fun prepare(id:String,board:String,at:Long,hypothesis:JSONObject) {
                events+=hypothesis.getString("kind")
                if (hypothesis.getString("kind")=="SHOT") {
                    assertFalse(hypothesis.has("target_index"))
                    assertFalse(hypothesis.has("object_stop"))
                }
            }
            override fun event(id:String,at:Long,state:String) { events+=state }
            override fun finish(id:String,at:Long,result:EvidenceResult):EvidenceResult {
                assertFalse(result.usable)
                events+=result.phase
                return result
            }
            override fun checkpoint(board:String,elapsed:Long,state:String,reason:String) {}
        }
        val data=object:PoolAutoDataset {
            override fun memory():PoolExperiment=error("legacy")
            override fun begin(trial:LabTrial,pixels:Pixels)=error("legacy")
            override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment)=error("legacy")
        }
        val practice=PowerPractice(60,60)
        val study=LearningSession(StudyRun(studyId(),studyId(),StudyRole.TRAIN,original,null,60000,drill=StudyDrill.BANK),journal) { at }
        val engine=PoolAutoPlay(LabSettings(untimed=true,learning=true,cap=60),data,practice,study)
        val meter=GaugeSample(gauge,195,true,null)
        fun advance(frame:Detection,p:Pixels):LabAction? {
            repeat(85) {
                at+=100
                engine.sample(at,frame,listOf(2))
                practice.frame(frame,meter,true,false,at,at,1024,576,1024,576,PowerHistory(),null,null) { error("unexpected") }
                val action=engine.frame(p,s,at,frame,true,true,false,original,PullHistory(),PoolExpertModel())
                if (action!=null || !engine.running) return action
            }
            return null
        }
        val placement=advance(empty,editor())
        assertTrue(engine.label,placement is LabAction.Edit)
        assertEquals(TableEdit.CUE,(placement as LabAction.Edit).kind)
        assertTrue(engine.claim(placement,at))
        assertFalse(engine.claim(placement,at))
        study.dispatched(true,at)
        engine.delivered(true,at+100)
        val planned=empty.copy(balls=listOf(white.copy(center=V(.55,.55))),
            ui=d.ui.copy(cueAngle=270.0,aimAngle=270.0,contact=V(.55,.03)))
        val shot=advance(planned,dark)
        assertTrue(engine.label,shot is LabAction.Shoot)
        assertEquals(listOf("SETUP","SENT","DELIVERED","PLACED","SHOT"),events)
        assertEquals(0,study.trials)
        assertEquals(0,study.usable)
        engine.stop("test")
        assertFalse(engine.claim(requireNotNull(shot),at))
    }

    @Test fun everyPlannedPatternHasTheRequiredRouteAndNoUnrelatedFallback() {
        val plan=JSONObject()
        val topics=mutableSetOf<StudyDrill>()
        for (i in 0..19) {
            val layout=StudyLayout.choose(StudyDrill.AUTO,i,true,plan)
            topics+=layout.drill
            val table=d.copy(balls=listOfNotNull(white.copy(center=layout.cue),red.copy(center=layout.target).takeUnless { layout.cueOnly }))
            val routes=if (layout.cueOnly) listOf(layout.railRoute(table)) else PoolShotPlanner.routes(table.positionBodies(),table.pockets,LabGroup.OPEN)
            assertTrue(layout.toString(),routes.any { layout.accepts(it) && PoolAutoAim.resolved(it.approach,390) })
            assertFalse(layout.accepts(LabRoute(1,null,0.0,0.0,1.0,1.0,false)))
            val solver=PoolShotOptimizer(table,LabSettings(untimed=true,learning=true,spin=true,cap=60),PoolCourse.baseline,
                PullHistory(),PoolExpertModel(),PoolExperiment(JSONObject().put("curriculum",plan)),layout=layout)
            repeat(30) { if (!solver.done) solver.step() }
            val choice=solver.winner
            assertNotNull(layout.toString(),choice)
            assertTrue(layout.accepts(requireNotNull(choice).route))
            assertEquals(layout.spin,choice.spin)
        }
        assertEquals(setOf(StudyDrill.DIRECT,StudyDrill.CUT,StudyDrill.BANK,StudyDrill.SPIN),topics)
    }
}
