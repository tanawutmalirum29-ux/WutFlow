package com.wutflow.app

import org.junit.Test
import kotlin.math.abs

class VisionAgentTest {
    private val farm = FarmSimulation()
    private var clock = 0L
    private fun send(agent: VisionAgent, frame: HarvestFrame, n: Int = 3): VisionReport {
        var report: VisionReport? = null
        repeat(n) {
            clock += 1600
            report = agent.observe(frame,null,clock,clock)
        }
        return requireNotNull(report)
    }

    @Test fun proposalsFromPixelsAndTaskFilter() {
        val f = farm.render()
        val all = VisionCore.detect(f,null,VisionTask.SURVEY)
        check(all.objects.map { it.state }.toSet()==WheatVisualState.entries.toSet()) { all.toString() }
        check(all.objects.size==4 && all.objects.single { it.label==null }.box.cx in .68.. .73)
        val wheat = VisionCore.detect(f,FrameMask(160,130,195,155),VisionTask.WHEAT)
        check(wheat.objects.map { it.state }.toSet()==setOf(WheatVisualState.EMPTY,WheatVisualState.GROWING))
        check(!wheat.seed && !wheat.sickle)
        val flat = HarvestFrame(640,360,IntArray(640*360){ 0xF0CC22 })
        check(VisionCore.detect(flat,null,VisionTask.SURVEY).objects.isEmpty())
    }

    @Test fun identityAcrossPanZoomOcclusionRestartAndStateChange() {
        var agent = VisionAgent(ObjectAtlas(),VisionTask.SURVEY)
        val base = farm.render()
        val first = send(agent,base,1)
        check(first.atlas.objects.isEmpty() && first.scan==null)
        val original = send(agent,base)
        check(original.atlas.objects.size==4) { original.atlas.objects.toString() }
        val ids = original.atlas.objects.associate { it.state to it.id }
        val shifts = listOf(FarmPose(.08,-.05),FarmPose(-.05,-.05,1.1),FarmPose(.025,.025,.95),FarmPose())
        for (pose in shifts) {
            val report = send(agent,farm.render(pose))
            check(report.fix==Fix.TRACKED && report.atlas.objects.size==4) { "$pose -> ${report.fix}, ${report.atlas.objects}" }
            check(abs(requireNotNull(report.pose).scale-pose.scale)<.02)
            check(report.scan!!.objects.associate { it.state to it.id }==ids) { "$pose -> ${report.scan}" }
            val blob = AtlasCodec.encode(report.atlas)
            check(runCatching { AtlasCodec.decode(blob.copyOf(blob.size-1)) }.isFailure)
            agent = VisionAgent(AtlasCodec.decode(blob),VisionTask.SURVEY)
        }
        val hidden = send(agent,farm.render(hidden=true))
        check(hidden.atlas.objects.size==4 && hidden.scan!!.objects.none { it.state==WheatVisualState.READY })
        val soil = send(agent,farm.render(harvested=true))
        check(soil.atlas.objects.size==4 && soil.atlas.objects.single { it.id==ids[WheatVisualState.READY] }.state==WheatVisualState.EMPTY)
        val bad = send(agent,FarmSimulation(987).render())
        check(bad.fix==Fix.LOCATING && bad.scan==null && bad.atlas==soil.atlas)
        val blocked = send(agent,HarvestFrame(640,360,IntArray(640*360)))
        check(blocked.fix==Fix.BLOCKED && blocked.scan==null && blocked.atlas==soil.atlas)
    }

    @Test fun uniqueMoveRequiresTwoViewsAndPreservesHistory() {
        val agent = VisionAgent(ObjectAtlas(),VisionTask.SURVEY) { _,hits ->
            hits.map { if (it.label==null) it.copy(label=Identity.local(Place.BARN)) else it }
        }
        val old = send(agent,farm.render()).atlas.objects.single { it.label?.kind==Place.BARN }
        val possible = send(agent,farm.render(moved=true),1)
        check(possible.atlas.objects.single { it.id==old.id }==old)
        val after = send(agent,farm.render(moved=true))
        val item = after.atlas.objects.single { it.id==old.id }
        check(item.moves.single().box==old.world && item.world.cy>old.world.cy+.2 && after.atlas.objects.size==4)
        check(after.atlas.neighbors(item).size==3)
    }

    @Test fun wheatNeverInvokesGeneralClassifierAndWarmDeviceSlowsDown() {
        val agent = VisionAgent(ObjectAtlas(),VisionTask.WHEAT) { _,_ -> error("Unrelated classifier") }
        val report = send(agent,farm.render())
        check(report.scan!!.objects.size==3)
        check(report.scan.recommendation()==WheatRecommendation.CHECK_STORAGE_AND_HARVEST_REPLANT)
        check(agent.delay(true)>agent.delay(false))
    }

    @Test fun noDuplicateIdsAcrossRealCadenceAndRepeatedZoom() {
        val agent = VisionAgent(ObjectAtlas(),VisionTask.SURVEY)
        val base = farm.render()
        val initial = send(agent,base)
        val original = initial.atlas.objects.associate { it.state to it.id }
        var report = initial
        for (step in listOf(0,1,2,3,2,1,0,-1,-2,0)) {
            val pose = FarmPose(-step*.025,-step*.025,1+step*.05)
            val frame = farm.render(pose)
            repeat(14) {
                clock+=agent.delay(false)
                report = agent.observe(frame,null,clock,clock)
                check(report.atlas.objects.size==4)
                check(report.atlas.keys.size<=SceneKey.LIMIT)
            }
            check(report.scan?.objects?.associate { it.state to it.id }==original) { "$step ${report.fix} ${report.scan}" }
        }
        check(report.atlas.objects.all { it.views.size in 2..3 })
    }

    @Test fun twoSimilarObjectsCannotAuthorizeAnAmbiguousMove() {
        val memory = ObjectMemory(ObjectAtlas())
        val look = Appearance(ByteArray(Appearance.SIZE))
        fun pen(x: Double) = Detection(ObjectBox(x,.5,.1,.1),Identity.local(Place.PEN),WheatVisualState.UNKNOWN,90,look)
        fun pair(x: Double) = VisionScan(listOf(pen(.2),pen(x)),false,false)
        repeat(2) { memory.observe(pair(.5),FarmPose(),clock++) { true } }
        val saved = memory.snapshot(emptyList())
        val observations = List(2) { memory.observe(pair(.8),FarmPose(),clock++) { true } }
        check(observations.last().objects.last().id==null)
        check(saved==memory.snapshot(emptyList()))
    }

    @Test fun interruptedEvidenceAndUnseenOldPositionCannotAuthorizeRelocation() {
        val memory = ObjectMemory(ObjectAtlas())
        fun scan(x: Double) = VisionScan(listOf(Detection(ObjectBox(x,.4,.1,.1),
            Identity.local(Place.BARN),WheatVisualState.UNKNOWN,97,Appearance(ByteArray(Appearance.SIZE)))),true,true)
        memory.observe(scan(.2),FarmPose(),clock++) { true }
        memory.interrupt()
        val first = memory.observe(scan(.2),FarmPose(),clock++) { true }
        check(first.objects.isEmpty() && !first.sickle && !first.seed)
        val second = memory.observe(scan(.2),FarmPose(),clock++) { true }
        check(second.sickle && second.seed)
        val old = memory.snapshot(emptyList())
        repeat(3) { memory.observe(scan(.6),FarmPose(),clock++) { false } }
        check(old==memory.snapshot(emptyList()))
    }
}
