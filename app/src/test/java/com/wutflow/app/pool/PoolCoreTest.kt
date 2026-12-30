package com.wutflow.app.pool

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import java.io.ByteArrayOutputStream

class PoolCoreTest {
    private val model=PoolCourse.baseline
    @Test fun collisionsRailsFrictionSpinAndPockets() {
        val line=listOf(Ball(0,V(.3,.42)),Ball(8,V(.7,.42)),Ball(1,V(1.2,.42)))
        val run=PoolPhysics.play(line,Shot(0.0,.9),model.k)
        assertTrue(run.stopped)
        assertEquals(listOf(8,1),run.events.filter { it.kind==Impact.BALL }.take(2).map { it.other })
        assertTrue(run.end.last().p!=line.last().p)
        assertEquals(.65,PoolPhysics.ghost(line[0],line[1],V(1.6,.42)).x,1e-8)
        val alone=listOf(Ball(0,V(.48,.44)))
        val rail=PoolPhysics.play(alone,Shot(90.0,1.0),model.k)
        assertTrue(rail.events.count { it.kind==Impact.CUSHION }>=2)
        assertTrue(rail.events.all { it.incoming.length()>=it.outgoing.length() })
        assertTrue(rail.path.zipWithNext().all { (a,b) -> b.ms>=a.ms })
        assertEquals(0.0,rail.path.last().v.length(),1e-9)
        val side=PoolPhysics.play(alone,Shot(90.0,1.0,V(.7,.2)),model.k)
        assertNotEquals(side.end,rail.end)
        val pocket=PoolPhysics.play(listOf(Ball(0,V(1.0,.5))),Shot(-90.0,.65),model.k)
        assertEquals(setOf(0),pocket.potted)
        assertEquals(Impact.POCKET,pocket.events.single().kind)
    }

    @Test fun syntheticRecognitionAndJpeg() {
        val balls=PoolCourse.generate(1,0,4).balls
        for (size in listOf(240,320,480)) {
            val f=PracticeTable.render(balls,size)
            val image=BufferedImage(f.w,f.h,BufferedImage.TYPE_INT_RGB)
            image.setRGB(0,0,f.w,f.h,f.rgb,0,f.w)
            val bytes=ByteArrayOutputStream().also { ImageIO.write(image,"jpg",it) }.toByteArray()
            val compressed=ImageIO.read(bytes.inputStream()).getRGB(0,0,f.w,f.h,null,0,f.w)
            for (pixels in listOf(f,Pixels(f.w,f.h,compressed))) {
                val d=requireNotNull(PoolVision.detect(pixels))
                assertEquals(6,d.pockets.size)
                assertEquals("size=$size ${d.balls}",(0..15).toSet(),d.known.map { it.id }.toSet())
                assertTrue(d.ready)
                assertTrue(balls.all { b -> (d.known.single { it.id==b.id }.p-b.p).length()<.012 })
            }
        }
        assertNull(PoolVision.detect(Pixels(640,320,IntArray(640*320) { 0x169c88 })))
    }

    @Test fun groupIconsDoNotCountAsBallsAndAPreviousMouthNeverBecomesVisible() {
        val balls=(0 until 15).map { Reading(it,V(.10+it*.11,.5),.03,.95) }
        val d=Detection(Bounds(40,100,840,500),PoolPhysics.pockets,balls,Indicators(),PoolSurround(1,6,7))
        assertTrue(d.ready)
        assertEquals(15,d.balls.size)
        assertFalse(d.copy(surround=PoolSurround(0,6,7)).ready)
        val history=PocketHistory()
        val occluded=d.copy(pockets=d.pockets.dropLast(1))
        history.observe(d,100)
        assertNull(history.observe(occluded,150))
        history.observe(d,200)
        history.observe(d,250)
        assertEquals(d.pockets.last(),history.observe(occluded,320))
        assertEquals(5,occluded.pockets.size)
        assertFalse(occluded.ready)
        assertNull(history.observe(occluded,1800))
    }

    @Test fun compactSmallDisksAreNotDoubleCounted() {
        val balls=listOf(Ball(0,V(.42,.45)),Ball(8,V(.74,.44)),Ball(3,V(1.22,.7)),Ball(1,V(1.46,.23)))
        for (h in listOf(112,128,160)) {
            val image=PracticeTable.render(balls,h)
            val d=requireNotNull(PoolVision.detect(image))
            assertEquals(6,d.pockets.size)
            assertEquals(balls.size,d.balls.size)
            for (b in balls) assertTrue(d.balls.any { (it.center-b.p).length()<.018 })
        }
    }

    @Test fun noInventedPocketsOrUnjustifiedPositions() {
        val f=PracticeTable.render(listOf(Ball(0,V(.8,.42))))
        for (y in 20..60) for (x in 340..380) f.rgb[y*f.w+x]=0x86513c
        val detection=PoolVision.detect(f)
        assertFalse(detection?.ready==true)
        assertNull(detection?.ui?.aimAngle)
        assertNull(detection?.ui?.power)
        assertNull(detection?.ui?.spin)
    }

    @Test fun readOnlyTracksUseMeasuredTimeAndSkipRepeatedPixels() {
        val tracker=PoolTracker("0.13.0",model)
        var out: JSONObject?=null
        listOf(.35,.35,.35,.50,.56,.61,.61,.61,.61).forEachIndexed { i,x ->
            val f=PracticeTable.render(listOf(Ball(0,V(x,.43)),Ball(8,V(1.2,.45))))
            tracker.feed(f,100L*i,2000L+i*100)?.let { out=it }
        }
        assertEquals(4,tracker.evaluations)
        val item=requireNotNull(out)
        assertEquals("observation",item.getString("source"))
        assertEquals("none",item.getString("failed_cases"))
        assertTrue(item.has("actual_results"))
        assertFalse(item.getBoolean("usable"))
        val track=item.getJSONArray("trajectories")
        assertEquals(100,track.getJSONArray(2).getInt(0))
        assertEquals(1.5,track.getJSONArray(2).getDouble(4),.04)
        assertFalse(item.has("screenshots"))
    }

    @Test fun pocketRequiresAnApproachAndRepeatedAbsence() {
        fun shot(y: Double): JSONObject {
            val tracker=PoolTracker("0.13.0",model)
            var record: JSONObject?=null
            listOf(.35,.35,.35,.22,y,null,null,null,null).forEachIndexed { i,pos ->
                val balls=listOfNotNull(Ball(0,V(.4,.53)),pos?.let { Ball(8,V(1.0,it)) })
                tracker.feed(PracticeTable.render(balls),100L*i,1000L+100*i)?.let { record=it }
            }
            return requireNotNull(record)
        }
        val vanished=shot(.17)
        assertEquals("uncertain",vanished.getString("failed_cases"))
        assertEquals(0,vanished.getJSONArray("potted").length())
        val down=shot(.063)
        assertEquals(8,down.getJSONArray("potted").getInt(0))
    }

    @Test fun exportedParametersMustImproveThePhysicsReplay() {
        val sample=System.getenv("WP_MODEL")?.let { parseModel(JSONObject(File(it).readText())) }
            ?: Model("1.1.0",Coefficients(2.24,.64001,.82001,.91,.12008))
        val scores=requireNotNull(PoolLearning.approve(model,sample))
        assertTrue(scores.second.final<scores.first.final)
        assertNull(PoolLearning.approve(sample,model))
        assertNull(PoolLearning.approve(model,model.copy(version="1.0.1")))
        val good=Model("1.2.0",Coefficients(2.24,.64,.82,.95,.12))
        assertNotNull(PoolLearning.approve(model,good))
        val report=File("build/reports/wp").apply { mkdirs() }
        report.resolve("physics-replay.txt").writeText("24 simulator cases\n${model.version} ${scores.first}\n${sample.version} ${scores.second}\n")
    }

    @Test fun curriculumRecoveryAndQualityGates() {
        var progress=Progress()
        val examples=mutableListOf<JSONObject>()
        var current=model
        repeat(120) {
            if (progress.stage==10 && examples.size>=10) return@repeat
            val stage=progress.stage
            val bin=progress.bin()
            val e=PoolCourse.measure(progress.scenario(bin),current)
            val record=PoolData.record("0.13.0",current,stage,bin,e,1730000000000L+it)
            progress.markReview(record)
            if (!record.getBoolean("passed") || record.getString("failed_cases")!="none") assertFalse(record.getBoolean("usable"))
            progress.accept(record)
            progress=Progress(JSONObject(progress.state.toString()))
            if (examples.size<stage) examples+=record
            val k=if (record.getBoolean("usable")) PoolLearning.estimate(e.runs.first(),current.k) else null
            if (k!=null && k!=current.k) {
                val candidate=Model("1.0.${it+1}",k)
                if (PoolLearning.approve(current,candidate)!=null) current=candidate
            }
        }
        assertEquals(progress.state.toString(),10,progress.stage)
        assertTrue(progress.total>=54 && progress.report().has("rail_deg"))
        assertNull(PoolLearning.approve(current,model))
        assertEquals(current,parseModel(JSONObject(current.json().toString())))
        assertThrows(IllegalArgumentException::class.java) { parseModel(model.json().put("game_id","hayday")) }
        val bytes=PoolData.batch(examples)
        assertEquals("pool",JSONObject(bytes.decodeToString()).getString("game_id"))
        val directory=File("build/reports/wp").apply { mkdirs() }
        directory.resolve("simulator-test.json").writeBytes(bytes)
        val trace=PoolData.replayTrace(examples)
        directory.resolve("replay.json").writeBytes(trace)
        val frames=ReplayFrames(trace.decodeToString())
        assertEquals(120,frames.count)
        val frame=frames.frame(0)
        assertEquals(ReplayFrames.HEIGHT,frame.h)
        assertEquals(ReplayFrames.WIDTH,frame.w)
        assertFalse(frames.frame(48).rgb.contentEquals(frames.frame(59).rgb))
        System.getenv("WP_RGB")?.let { target ->
            File(target).outputStream().buffered().use { output ->
                repeat(frames.count) { n ->
                    for (pixel in frames.frame(n).rgb) {
                        output.write(pixel shr 16)
                        output.write(pixel shr 8)
                        output.write(pixel)
                    }
                }
            }
        }
    }
}
