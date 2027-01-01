package com.wutflow.app.pool

import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.abs

class ShotAtlasTest {
    @get:Rule val temp=TemporaryFolder()
    private val model=PoolCourse.baseline
    private val history=PullHistory()
    private val expert=PoolExpertModel()
    private val holes=listOf(V(-.02026,-.01378),V(.99872,-.04627),V(2.01972,-.01327),
        V(-.02008,1.02171),V(.9994,1.03775),V(2.0077,1.01542))
    private val d=Detection(Bounds(122,136,901,525),holes,listOf(Reading(0,V(1.0,.84),.0295,.99),
        Reading(null,V(1.0,.25),.0295,.35)),Indicators(meter=Bounds(39,195,43,474),pull=.0),positionsOnly=true)
    private val bodies=d.positionBodies()
    private val route=requireNotNull(PoolShotPlanner.direct(bodies,holes,1,1))
    private val hint=requireNotNull(AtlasHint.from(bodies,holes,route,Shot(route.angle,.22),0,100,0,.8))
    private fun data(rows:List<AtlasHint> = listOf(hint),rev:Int=1)=ShotAtlas.encode(model,rev,rows)
    private fun library(vararg rows:AtlasHint)=AtlasLibrary(model,ShotAtlas.read(data(rows.toList()),model))
    private fun plan(frame:Detection=d,slot:Int=1,automatic:Boolean=true,source:AtlasLibrary?=library(hint),
                     rails:Boolean=false):DirectShot {
        val job=DirectShot(frame,1,slot,35,autoPower=automatic,allowIndirect=rails)
        job.solve(model,history,expert,source)
        return job
    }
    private fun verify():DirectShot {
        val measured=d.copy(ui=d.ui.copy(aimAngle=route.angle,cueAngle=route.angle))
        val job=DirectShot(measured,1,1,35,verify=true,autoPower=true,chosen=route)
        assertNotNull(job.solve(model,history,expert,library(hint)))
        assertFalse(job.usedAtlas)
        assertTrue(job.confirmedWith(model))
        return job
    }
    private fun rejected(block:()->Unit)=assertTrue(runCatching(block).isFailure)

    @Test fun bundledAtlasPacksMatchTheirExactModels() {
        val assets=listOf(File("src/main/assets"),File("app/src/main/assets"))
            .first { File(it,"wp-grid-v1.json").isFile }
        val seeded=parseModel(JSONObject(File(assets,"wp-grid-v1.json").readText()).getJSONObject("model"))
        for (expected in listOf(model,seeded)) {
            val bytes=File(assets,ShotAtlas.asset(expected.version)).readBytes()
            val atlas=ShotAtlas.read(bytes,expected)
            assertEquals(1,atlas.revision)
            assertTrue(atlas.size>0)
            assertTrue(atlas.size<=ShotAtlas.MAX_ROWS)
            rejected { ShotAtlas.read(bytes,expected.copy(k=expected.k.copy(drag=expected.k.drag+.001))) }
        }
    }

    @Test fun sameGridAndGeometrySurviveQuantisationNearCellBoundaries() {
        assertEquals(32,PoolGrid.COUNT)
        for (i in 0 until 32) {
            assertEquals(i,PoolGrid.cell(PoolGrid.center(i)))
            assertTrue(i in PoolGrid.neighbours(i))
        }
        val snapped=hint.copy(cue=V(.999999,.24997),target=V(1.25001,.5),blocker=V(.62,.42),
            kick=1,bank=3,kind=AtlasHint.RAIL,side=-.00165,obstacles=1,spin=V(-.22,.22))
        val atlas=ShotAtlas.read(data(listOf(hint,snapped,hint.copy(pocket=0))),model)
        assertEquals(3,atlas.size)
        assertEquals(3*32+6145*4+data().size-32,atlas.retainedBytes)
        val result=atlas.lookup(bodies[0].copy(p=snapped.cue),bodies[1].copy(p=snapped.target),
            snapped.blocker,1,1,snapped.spin).single()
        assertEquals(snapped.side,result.side,1e-7)
        assertEquals(1,result.kick)
        assertEquals(3,result.bank)
        assertTrue((requireNotNull(result.blocker)-requireNotNull(snapped.blocker)).length()<1e-5)
        assertTrue(atlas.lookup(bodies[0],bodies[1],null,0,2,V.ZERO).isEmpty())
        assertTrue(atlas.lookup(bodies[0],bodies[1],null,0,1,V(.55,.0)).isEmpty())
    }

    @Test fun staleOrDamagedDataAndTrainingOverridesMustNeverBeLoaded() {
        val bytes=data()
        rejected { ShotAtlas.read(bytes,model.copy(version="7.7.7")) }
        rejected { ShotAtlas.read(bytes,model.copy(k=model.k.copy(drag=.77))) }
        rejected { ShotAtlas.read(bytes.copyOf(bytes.size-1),model) }
        rejected { ShotAtlas.read(bytes.copyOf().apply { this[0]=0 },model) }
        rejected { ShotAtlas.read(ByteArray(ShotAtlas.MAX_BYTES+1),model) }
        rejected { data(listOf(hint.copy(percent=9))) }
        rejected { ShotAtlas.read(data(listOf(hint.copy(radii=V(.012,.031)))),model) }
        rejected { ShotAtlas.read(data(listOf(hint.copy(kind=AtlasHint.RAIL))),model) }
        assertNull(AtlasHint.from(bodies,holes,route.copy(second=2),Shot(route.angle,.35),0,0,0,.8))
        val root=temp.newFolder()
        // Loss of the reference and local files must leave search available.
        File(root,"recent.bin").writeBytes(byteArrayOf(1,2))
        val store=AtlasStore(root) { _,_-> error("missing") }
        val fallback=plan(source=store.open(model))
        assertFalse(fallback.usedAtlas)
        assertNotNull(fallback.solution)
    }

    @Test fun onlyTheCurrentTargetPocketAndSpinCanUseARebuiltLine() {
        val planned=plan()
        assertTrue(planned.usedAtlas)
        assertTrue(planned.simulations>=5)
        assertEquals(22,planned.solution?.percent)
        val moved=d.balls[1].copy(center=V(1.005,.25))
        val swapped=d.copy(balls=listOf(d.balls[0],moved),pockets=holes.reversed())
        val rescaled=swapped.copy(table=Bounds(100,50,2100,1050))
        val other=plan(rescaled,4)
        assertTrue(other.usedAtlas)
        assertEquals(4,other.solution?.route?.pocket)
        assertNotEquals(route.angle,requireNotNull(other.solution).angle,1e-4)
        assertFalse(plan(automatic=false).usedAtlas)
        assertFalse(plan(d.copy(ui=d.ui.copy(spin=V(.25,.0)))).usedAtlas)
        assertFalse(plan(d.copy(balls=listOf(d.balls[0],moved.copy(remembered=true)))).usedAtlas)
        assertFalse(plan(source=AtlasLibrary(model.copy(version="2.0.0"),null)).usedAtlas)
        val occluded=d.copy(balls=d.balls+Reading(null,V(1.0,.5),.0295,.35))
        assertNull(plan(occluded).solution)
        val wrong=plan(source=library(hint.copy(percent=10,side=.1)))
        assertFalse(wrong.usedAtlas)
        assertNotNull(wrong.solution)
        val cancelled=DirectShot(d,1,1,35,autoPower=true)
        assertNull(cancelled.solve(model,history,expert,library(hint)){ cancelled.simulations>0 })
        assertNull(cancelled.solution)
    }

    @Test fun preferABoardDirectOverTheOnlyBankInTheIndexAndOverRejectedHeadings() {
        val bank=hint.copy(kind=AtlasHint.RAIL,kick=2,stability=100)
        val result=plan(source=library(bank),rails=true)
        assertFalse(requireNotNull(result.solution).route.indirect)
        assertFalse(result.usedAtlas)
        val retry=DirectShot(d,1,1,35,autoPower=true,allowIndirect=false,rejectedAngles=listOf(route.angle))
        val selected=retry.solve(model,history,expert,library(hint))
        assertFalse(retry.usedAtlas)
        assertTrue(selected==null || abs(PoolAutoAim.error(selected,route.angle))>PoolAutoAim.TOLERANCE)
        val prep=AimPreparation(d,1,35)
        prep.prepare(model,history,expert,library(hint)){ prep.candidate(d,1,1)!=null }
        assertEquals(22,prep.candidate(d,1,1)?.percent)
        val live=DirectShot(d,1,1,75,autoPower=true,prepared=prep.candidate(d,1,1))
        assertNotNull(live.solve(model,history,expert,library(hint)))
        assertTrue(live.usedPreparation)
        assertTrue(live.usedAtlas)
        assertTrue(live.simulations>=1)
    }

    @Test fun visiblePotWithLaterCueScratchCannotOverrideThePowerSearch() {
        val shot=Shot(route.angle,.35)
        val launch=PoolPreviewPhysics.launch(requireNotNull(PoolMouths.read(holes)),shot,model,history,35)
        val trace=PoolPreviewPhysics.play(bodies,shot,model,holes,null,launch,fixedStep=true)
        assertTrue(trace.potted.toString(),trace.potted==setOf(1,0))
        val checked=plan(source=library(hint.copy(percent=35)))
        assertFalse(checked.usedAtlas)
        assertNotEquals(35,checked.solution?.percent)
        assertNotNull(checked.solution)
    }

    @Test fun exactVerificationCanSeedPersistentFallbackButCanNeverBypassNewBlockers() {
        val folder=temp.newFolder()
        val store=AtlasStore(folder) { _,_->error("no pack") }
        val empty=requireNotNull(store.open(model))
        assertEquals(0,empty.localSize)
        assertNull(empty.remember(plan()))
        val verified=verify()
        assertNull(AtlasLibrary(model.copy(version="1.1.1"),null).remember(verified))
        store.saveRecent(empty,verified)
        store.saveRecent(empty,verified)
        val reopened=requireNotNull(store.open(model))
        assertEquals(1,reopened.localSize)
        assertTrue(plan(source=reopened).usedAtlas)
        val extra=d.copy(balls=d.balls+Reading(null,V(1.0,.45),.0295,.35))
        assertNull(plan(extra,source=reopened).solution)
        assertEquals(0,store.open(model.copy(k=model.k.copy(drag=.675)))?.localSize)
        File(folder,"recent.bin").writeBytes(ByteArray(4096))
        assertFalse(plan(source=store.open(model)).usedAtlas)
    }

    @Test fun independentSignedUpdateOnlyReplacesAnOlderMatchingCatalogue() {
        val keys=KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        fun sign(bytes:ByteArray)=Signature.getInstance("SHA256withECDSA").apply {
            initSign(keys.private)
            update("WutFlow/WP/ShotAtlas/v1\n".encodeToByteArray())
            update(bytes)
        }.sign()
        val root=temp.newFolder()
        val store=AtlasStore(root) { name,_-> if (name.endsWith(".der")) keys.public.encoded else data() }
        val manifest=JSONObject().put("schema",1).put("game_id","pool").put("kind","wp-shot-atlas")
            .put("revisions",JSONObject().put(ShotAtlas.DYNAMICS,JSONObject().put(model.version,2)))
        val index=manifest.toString().encodeToByteArray()
        assertEquals(2,AtlasRelease.discover(index,model,1))
        assertNull(AtlasRelease.discover(index,model,2))
        assertNull(AtlasRelease.discover(index,model.copy(version="7.7.7"),0))
        rejected { AtlasRelease.discover(manifest.put("game_id","other").toString().encodeToByteArray(),model,1) }
        val update=data(rev=2)
        val signature=sign(update)
        rejected { store.install(model,2,sign(data()),update) }
        rejected { store.install(model,3,signature,update) }
        assertEquals(1,store.open(model)?.revision)
        store.install(model,2,signature,update)
        assertEquals(2,store.open(model)?.revision)
        rejected { store.install(model,2,signature,update) }
        rejected { store.install(model,1,sign(data()),data()) }
        rejected { store.install(model.copy(k=model.k.copy(drag=.41)),2,signature,update) }
        assertEquals(2,store.open(model)?.revision)
        root.listFiles()!!.single().writeBytes(ByteArray(512))
        assertEquals(1,store.open(model)?.revision)
    }
}
