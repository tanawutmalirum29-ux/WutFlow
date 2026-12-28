package com.wutflow.app

import java.io.File
import javax.imageio.ImageIO
import org.json.JSONArray
import org.junit.Test

/** Per-class one-to-one IoU evaluation. Unlabeled predictions count as misses for known classes.
 * A local, held-out set can be supplied without committing the images to Git. */
class VisionEvaluationTest {
    private data class Truth(val kind: String, val box: ObjectBox)
    private data class Counts(var hits: Int=0,var falsePositives: Int=0,var misses: Int=0)
    private val counts = sortedMapOf<String,Counts>()
    private fun record(frame: HarvestFrame, truth: List<Truth>) {
        val predictions = VisionCore.detect(frame,null,VisionTask.SURVEY).objects
            .filter { it.label!=null }.sortedByDescending { it.score }
        val remaining = truth.toMutableList()
        for (prediction in predictions) {
            val kind = requireNotNull(prediction.label).kind.name
            val best = remaining.filter { it.kind==kind }.maxByOrNull { it.box.iou(prediction.box) }
            val counter = counts.getOrPut(kind) { Counts() }
            if (best!=null && best.box.iou(prediction.box)>=.5) {
                counter.hits++
                remaining.remove(best)
            } else counter.falsePositives++
        }
        for (miss in remaining) counts.getOrPut(miss.kind) { Counts() }.misses++
    }

    private fun write(name: String) {
        val file = File("build/reports/vision/$name.csv")
        requireNotNull(file.parentFile).mkdirs()
        fun ratio(n: Int,total: Int) = if (total==0) "" else (n.toDouble()/total).toString()
        file.printWriter().use { out ->
            out.println("class,tp,fp,fn,precision,recall")
            for ((kind,c) in counts) out.println(listOf(kind,c.hits,c.falsePositives,c.misses,
                ratio(c.hits,c.hits+c.falsePositives),ratio(c.hits,c.hits+c.misses)).joinToString(","))
        }
    }

    @Test fun simulatedViews() {
        val farm = FarmSimulation(191)
        for (zoom in 90..115 step 5) for (pan in -2..2) {
            val s = zoom/100.0
            val pose = FarmPose((1-s)/2+pan*.055,(1-s)/2,s)
            fun expected(kind: String,x: Int,y: Int,width: Int) =
                Truth(kind,ObjectBox(x/640.0,y/360.0,width/640.0,width/720.0).transform(pose))
            record(farm.render(pose),listOf(expected("RIPE",178,140,96),
                expected("SOIL",326,240,92),expected("GROWING",300,124,94)))
        }
        write("simulation")
        check(counts.keys==setOf("RIPE","SOIL","GROWING"))
        check(counts.values.all { it.falsePositives==0 && it.hits>=27 }) { counts.toString() }
    }

    @Test fun localImagesIfProvided() {
        val path = System.getenv("WUTFLOW_VISION_EVAL")
        org.junit.Assume.assumeTrue("No labeled images supplied",!path.isNullOrBlank())
        val manifest = File(requireNotNull(path))
        val frames = JSONArray(manifest.readText())
        require(frames.length()>0)
        for (i in 0 until frames.length()) {
            val row = frames.getJSONObject(i)
            val file = File(manifest.parentFile,row.getString("image"))
            val img = requireNotNull(ImageIO.read(file))
            val w = img.width
            val h = img.height
            require(w in 120..640 && h in 120 until w)
            val objects = row.getJSONArray("objects")
            val truth = List(objects.length()) { j ->
                val b = objects.getJSONArray(j)
                Truth(Place.valueOf(b.getString(0)).name,ObjectBox(b.getDouble(1),b.getDouble(2),
                    b.getDouble(3),b.getDouble(4)))
            }
            record(HarvestFrame(w,h,img.getRGB(0,0,w,h,null,0,w)),truth)
        }
        write("held-out")
    }
}
