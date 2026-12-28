package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The initial fence and field contours are measured independently of the editable cell labels.
 * Learn only patches that stayed still across three clean, aligned observations. No bitmap survives.
 */
internal class AlignmentLearning {
    private val samples = ArrayList<Scene>(3)

    fun observe(plan: FarmPlan, frame: HarvestFrame, mask: FrameMask?, reading: FarmReading): FarmAlignment? {
        val marks = plan.alignment ?: return null
        val pose = reading.pose
        if (pose == null || !reading.ready || !MapCheck.agrees(plan,FarmPose(),pose)) {
            samples.clear()
            return null
        }
        val image = Scene.from(frame,mask,null,dense=true)
        if (samples.size==3) samples.removeAt(0)
        samples.add(image)
        if (samples.size<3) return null
        val previous = samples.dropLast(1).map { scene -> scene.points.associateBy { it.y*image.w+it.x } }
        val stable = image.points.filter { point ->
            previous.all { points ->
                (-1..1).any { dy -> (-1..1).any { dx ->
                    val old = points[(point.y+dy)*image.w+point.x+dx]
                    old!=null && old.samples.indices.sumOf { abs(point.samples[it]-old.samples[it]) } <= 25*9
                } }
            }
        }
        val patches = stable.map { point ->
            point to plan.coordinates(CalibrationPoint((point.x*1e6/image.w).roundToInt(),
                (point.y*1e6/image.h).roundToInt()),pose)
        }

        fun edgeReference(q: CalibrationQuad,innerLimit: Double): VisualAnchor? {
            val corners = q.corners.map { plan.coordinates(it,FarmPose()) }
            val edges = ArrayList<Feature>()
            val context = ArrayList<Feature>()
            val sides = mutableSetOf<Int>()
            for ((feature,p) in patches) {
                // Positive distances are inside. Ignore the moving herd and changing crop canopy.
                var nearest = Double.POSITIVE_INFINITY
                var side = 0
                for (i in 0..3) {
                    val a = corners[i]
                    val b = corners[(i+1)%4]
                    val dx = b.first-a.first
                    val dy = b.second-a.second
                    val distance = (dx*(p.second-a.second)-dy*(p.first-a.first))/hypot(dx,dy)
                    if (distance<nearest) { nearest=distance; side=i }
                }
                if (nearest in -.32..innerLimit) { edges += feature; sides += side }
                else if (nearest in -1.5..-.32) context += feature
            }
            if (sides.size < 3 || edges.size < Scene.MIN_VOTES) return null
            fun sample(p: List<Feature>): Scene {
                val n = minOf(p.size,48)
                return Scene(frame.w,frame.h,List(n) { p[it*p.size/n] })
            }
            val perimeter = sample(edges)
            return VisualAnchor(pose,perimeter,sample(context),perimeter.points.indices.toSet())
        }
        return marks.copy(fenceEdges=edgeReference(marks.fence,.32),fieldEdges=edgeReference(marks.field,.13))
    }
}
