package com.wutflow.app

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class HybridVisionTest {
    private val view = LivePlotViewport(1280,720,0,0,1280,720)
    private val base = FarmPlan(FieldGrid.begin(WheatGrid.tile,view)!!,16.0/9)
    private val soil = 0x93451d
    private val road = 0xaaaaaa
    private val field = FarmCell(0,0)
    private val index = base.index(field)!!
    private val stable = FarmReading(FarmPose(),null,null,true,23,false)

    private fun frame(color: Int) = HarvestFrame(640,360,IntArray(640*360) { color })

    private fun sample(kind: Place,color: Int): FarmObject {
        val image = frame(color)
        val g = AnchorGeometry.from(base,field,FarmPose(),640,360,FarmObject(kind))!!
        val vector = ObjectFeatures.describe(image,g.polygons)
        val scene = Scene(640,360,emptyList())
        val ref = VisualAnchor(FarmPose(),scene,scene,emptySet(),examples=List(4) { vector })
        return FarmObject(kind,anchor=VisualAnchor.decode(ref.encode()))
    }

    private val map = base.put(field,sample(Place.SOIL,soil))!!
        .put(FarmCell(-5,-5),sample(Place.ROAD,road))!!

    @Test fun gridVotingIsIndependentOfLabelTraining() {
        val model = ObjectClassifier.train(map)
        assertEquals(setOf(Place.SOIL,Place.ROAD),model.labels)
        assertFalse(map.hasObstruction)
        assertTrue(map.landmarks.isEmpty())
        assertEquals(field,map.cellForIndex(index))
        assertEquals(Place.SOIL,model.predict(sample(Place.SOIL,0x984623).anchor!!.examples.first()))
        assertEquals(Place.ROAD,model.predict(sample(Place.ROAD,0xababab).anchor!!.examples.first()))
        assertNull(model.predict(sample(Place.OTHER,0x05ff03).anchor!!.examples.first()))
        val updated = map.put(field,null)!!
        assertNull(ObjectClassifier.train(updated).predict(sample(Place.ROAD,road).anchor!!.examples.first()))
        val tied = map.put(FarmCell(5,5),sample(Place.TREE,soil))!!
        assertNull(ObjectClassifier.train(tied).predict(sample(Place.SOIL,soil).anchor!!.examples.first()))
    }

    @Test fun classificationCannotUnlockLostOrFrozenFramesAndStopsOnConflict() {
        var loads = 0
        val hybrid = HybridVision { loads++; emptyList() }
        fun check(color: Int,t: Long,state: FarmReading = stable,mask: FrameMask? = null) =
            hybrid.verify(map,frame(color),state,t,ReferenceMode.PLANT,emptySet(),setOf(index),mask)
        assertNull(check(soil,5,stable.copy(stable=false)))
        assertNull(check(soil,6,stable.copy(pose=null)))
        assertNull(check(soil,7,stable.copy(frozen=true)))
        assertNull(check(soil,8,stable.copy(confidence=33)))
        assertEquals(0,loads)
        assertEquals(Decision.MATCH,check(soil,100)!!.decision)
        assertEquals(Decision.DEFER,check(soil,599)!!.decision)
        val wrong = check(road,600)!!
        assertTrue(wrong.blocked)
        assertEquals(Place.SOIL,wrong.expected)
        assertEquals(Place.ROAD,wrong.observed)
        assertTrue(check(0x00ff00,1100)!!.blocked)
        assertTrue(check(soil,1600,mask=FrameMask(0,0,640,360))!!.blocked)
        assertEquals(1,loads)
    }

    @Test fun trainedDataSurvivesZoomAndDoesNotClassifyInvisibleCells() {
        val hybrid = HybridVision()
        val zoom = stable.copy(pose=FarmPose(-.05,-.05,1.10),anchors=1)
        val result = hybrid.verify(map,frame(soil),zoom,0,ReferenceMode.INSPECT,emptySet(),setOf(index),null)
        assertEquals(Decision.MATCH,result?.decision)
        val offscreen = stable.copy(pose=FarmPose(-1.0,.1))
        val lost = hybrid.verify(map,frame(soil),offscreen,800,ReferenceMode.PLANT,emptySet(),setOf(index),null)
        assertEquals(Decision.UNCERTAIN,lost?.decision)
    }

    @Test fun externalModelValidationDoesNotReplaceAWorkingFileOnFailure() {
        val folder = Files.createTempDirectory("wfmtest").toFile()
        try {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeBytes("WFM1")
                out.writeShort(2)
                for ((name,value) in listOf("SOIL" to 30,"ROAD" to 170)) {
                    out.writeByte(name.length)
                    out.writeBytes(name)
                    out.write(ByteArray(96) { value.toByte() })
                }
            }
            val data = bytes.toByteArray()
            FarmModels.install(folder,data.inputStream())
            for (bad in listOf(data.copyOf(100),data+1.toByte(),ByteArray(69000),data.clone().also { it[7]=33 })) {
                assertTrue(runCatching { FarmModels.install(folder,bad.inputStream()) }.isFailure)
            }
            val model = ObjectClassifier(FarmModels.load(folder))
            assertEquals(Place.ROAD,model.predict(ByteArray(96) { 171.toByte() }))
            FarmModels.remove(folder)
            assertTrue(FarmModels.load(folder).isEmpty())
        } finally { folder.deleteRecursively() }
    }
}
