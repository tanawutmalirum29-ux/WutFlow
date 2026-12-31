package com.wutflow.app.pool.research

import com.wutflow.app.CaptureLease
import com.wutflow.app.CaptureMode
import com.wutflow.app.pool.*
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResearchReportTest {
    @get:Rule val tmp=TemporaryFolder()

    @Test fun researchLeaseExcludesOtherModesAndCannotBeReused() {
        val lease=CaptureLease()
        val key=lease.reserve(CaptureMode.RESEARCH)!!
        assertNull(lease.reserve(CaptureMode.POOL))
        assertEquals(CaptureMode.RESEARCH,lease.claimMode(key))
        assertNull(lease.reserve(CaptureMode.NORMAL))
        assertTrue(lease.releaseActive(key))
        assertNull(lease.claimMode(key))
        assertNotNull(lease.reserve(CaptureMode.POOL))
    }

    @Test fun onlyTablePixelsSurviveMasking() {
        val frame=Pixels(8,6,IntArray(48) { it+1 })
        EvidenceVideo.mask(frame,Bounds(2,1,6,4))
        for (i in frame.rgb.indices)
            assertEquals(if (i%8 in 2..5 && i/8 in 1..3) i+1 else 0,frame.rgb[i])
    }

    @Test fun detectorAndEncoderInputsRemainSeparate() {
        // Calibration fixture, never used as game data.
        val frame=PracticeTable.render(listOf(Ball(0,V(.45,.65)),Ball(1,V(1.3,.5))))
        val detection=requireNotNull(PoolVision.detect(frame,FrameAudit(),opticalOnly=true))
        assertTrue(detection.balls.isNotEmpty())
        assertTrue(detection.balls.none { it.remembered })
        assertNull(detection.ui.guide)
        assertEquals(6,detection.pockets.size)
    }

    @Test fun streamRotationAndPrivateZipInventory() {
        val dir=tmp.newFolder("session")
        for (name in listOf("access_capabilities","game_metadata","device_info","binary_inspection"))
            dir.save("$name.json",JSONObject())
        val run=ResearchSession(ResearchLog(dir),RunSettings(60,false,"free","VALIDATION"),960,480)
        for (i in 0..2400) {
            val stamp=77L+i*33333333L
            run.frame(run.clock.accept(stamp)!!,stamp,null,"BOUNDS",null,200L)
        }
        run.finish(false,"STOP",null)
        assertEquals(3,ResearchLog.blocks(dir,Stream.RAW).size)
        assertEquals(2401L,dir.readJson("summary.json").getLong("frames"))
        assertEquals(0L,dir.readJson("summary.json").getLong("samples"))
        File(dir,"private.txt").writeText("should never be attached")
        File(dir,"capture.mp4").writeText("unverified")
        val archive=tmp.newFile("report.zip")
        ResearchExport.write(dir,archive.outputStream(),true)
        ZipFile(archive).use { zip ->
            fun read(name:String)=zip.getInputStream(requireNotNull(zip.getEntry(name))).use { it.readBytes() }
            val manifest=JSONObject(read("manifest.json").decodeToString())
            val entries=manifest.getJSONArray("files")
            assertFalse(manifest.getBoolean("video_included"))
            assertNull(zip.getEntry("private.txt"))
            assertNull(zip.getEntry("capture.mp4"))
            assertEquals(zip.size()-1,entries.length())
            for (i in 0 until entries.length()) {
                val item=entries.getJSONObject(i)
                val bytes=read(item.getString("name"))
                assertEquals(item.getString("sha256"),MessageDigest.getInstance("SHA-256").digest(bytes).hex())
            }
            assertEquals(2402,read("raw_observations.jsonl").decodeToString().lineSequence().count { it.isNotEmpty() })
            for (stream in Stream.entries) assertNotNull(zip.getEntry(stream.path))
            assertTrue(read("experiment_results.csv").decodeToString().startsWith("shot,"))
        }
    }

    @Test fun protocolWeightsAndAllFivePercentSteps() {
        assertEquals((5..100 step 5).toList(),Protocol.conditions.filter { it.startsWith("power_") }
            .map { it.substringAfter('_').toInt() })
        for (key in listOf("power_95","cut_85","rails_5"))
            assertTrue(Protocol.repetitions(key)>Protocol.repetitions("power_5"))
    }
}
