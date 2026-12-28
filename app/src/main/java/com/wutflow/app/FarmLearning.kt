package com.wutflow.app

import kotlin.math.abs
import kotlin.math.hypot

internal data class LearnedObject(val cell: FarmCell, val anchor: VisualAnchor, val pictures: List<ReferencePicture>)

/** Used exclusively while the user-confirmed object is visible and every W window is detached. */
internal class FarmLearning {
    private val scenes = mutableListOf<Scene>()
    private val vectors = mutableListOf<ByteArray>()
    private val pictures = mutableListOf<ReferencePicture>()
    private var baseline: FarmPose? = null

    fun reset() {
        vectors.clear()
        scenes.clear()
        pictures.clear()
        baseline = null
    }

    fun observe(frame: HarvestFrame, reading: FarmReading, plan: FarmPlan, cell: FarmCell,
                displayWidth: Int, displayHeight: Int): LearnedObject? {
        val pose = reading.pose
        if (!reading.calibrated || !reading.stable || !reading.scaleSafe || reading.confidence < 85 || pose == null || reading.frozen) {
            reset()
            return null
        }
        val geometry = AnchorGeometry.from(plan,cell,pose,frame.w,frame.h) ?: run { reset(); return null }
        val box = geometry.context
        val delta = baseline?.inverse()?.then(pose)
        if (delta != null && (abs(delta.scale-1) > .004 || hypot(delta.x*frame.w,delta.y*frame.h) > 1.5)) reset()
        baseline = pose
        val sample = Scene.from(frame,plan.game.mask(frame.w,frame.h,null),null,dense=true,region=FrameMask(box.x,box.y,box.x+box.width,box.y+box.height))
        vectors += ObjectFeatures.describe(frame,geometry.polygons)
        scenes += sample
        pictures += AnchorImages.render(frame,geometry,displayWidth,displayHeight)
        if (scenes.size < 3) return null
        val learned = if (geometry.item.kind.weight > 0) VisualAnchor.learn(plan,cell,pose,scenes) else null
        if (learned != null && (learned.edges.points.size >= 16 || scenes.size == 5))
            return LearnedObject(cell,learned.withExamples(vectors.toList()),pictures.toList())
        if (scenes.size == 5) {
            // A clean, low-texture selection is useful for review, never for camera correction.
            val empty = Scene(frame.w,frame.h,emptyList())
            return LearnedObject(cell,VisualAnchor(pose,empty,empty,emptySet(),examples=vectors.toList()),pictures.toList())
        }
        return null
    }
}

/** Frame targets include capture and processing time. Back off when the device cannot keep up. */
internal class FrameCadence {
    private var cost = 0L
    fun delay(reading: FarmReading, elapsed: Long, interacting: Boolean, liveGrid: Boolean = false): Long {
        cost = if (cost == 0L) elapsed else (cost*3+elapsed)/4
        val interval = when {
            reading.pose == null -> 700L
            liveGrid && !reading.stable -> 120L
            reading.stable && !interacting -> 2300L
            else -> 240L
        }
        return (maxOf(interval,cost*2)-elapsed).coerceIn(60,3000)
    }
}

/** Discard pending frames on both edges of a focusable name edit. No text is inspected. */
internal class NameEditPause {
    private var editing = false
    private var resumeAt = 0L

    fun set(active: Boolean,now: Long) {
        if (editing && !active) resumeAt = now+450
        editing = active
    }

    fun paused(at: Long) = editing || at < resumeAt
}
