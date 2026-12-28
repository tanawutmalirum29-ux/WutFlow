package com.wutflow.app

import kotlin.math.abs

internal enum class Fix { BLOCKED, PRODUCTION_MENU, FIELD_MENU, LOCATING, CHECKING, TRACKED }
internal data class VisionReport(val fix: Fix, val atlas: ObjectAtlas, val pose: FarmPose? = null,
    val scan: VisionScan? = null, val image: HarvestFrame? = null, val time: Long = 0,
    val matches: Int = 0, val error: Double = 0.0, val menu: Identity? = null, val controls: FieldControls? = null)

/** Worker-confined. Motion predicts where to look, but only a distributed match against a
 * saved keyframe authorizes world coordinates. A lost camera never starts a second atlas. */
internal class VisionAgent(initial: ObjectAtlas, private val task: VisionTask,
                           private val classify: (HarvestFrame,List<Detection>)->List<Detection> = { _,d -> d }) {
    private val memory = ObjectMemory(initial)
    private val keys = Keyframes(initial.keys)
    private var last: Scene? = null
    private var pose: FarmPose? = null
    private var nextScan = 0L
    private var quiet = 0
    private var report = VisionReport(Fix.LOCATING,initial)

    fun delay(warm: Boolean): Long = when {
        warm -> 650
        report.fix==Fix.BLOCKED || report.fix==Fix.PRODUCTION_MENU || report.fix==Fix.FIELD_MENU || report.fix==Fix.LOCATING -> 450
        quiet>=6 -> 460
        else -> 140
    }

    private fun pause(status: Fix): VisionReport {
        memory.interrupt()
        quiet = 0
        if (status!=Fix.CHECKING) {
            pose = null
            last = null
        }
        report = VisionReport(status,report.atlas)
        return report
    }

    fun observe(frame: HarvestFrame, mask: FrameMask?, elapsed: Long, time: Long, warm: Boolean=false): VisionReport {
        if (FarmScreen.obscured(frame,mask)) return pause(Fix.BLOCKED)
        val sparse = Scene.from(frame,mask,null)
        val motion = last?.match(sparse,distributed=true) ?: last?.flowTo(frame,mask)
        last = sparse
        val prediction = motion?.let { pose?.then(it.pose) }
        val moving = motion==null || abs(motion.pose.scale-1)>.008 ||
            abs(motion.pose.x)*frame.w>2 || abs(motion.pose.y)*frame.h>2
        pose = prediction
        if (elapsed<nextScan) {
            // A weak inter-frame track may hide the preview, but cannot cancel two independent
            // dense matches on a sparse farm. Observations are verified in world coordinates.
            if (moving && report.scan!=null) {
                quiet = 0
                report = VisionReport(Fix.CHECKING,report.atlas)
            }
            return report
        }
        nextScan = elapsed + when {
            warm -> 1450L
            quiet>=6 -> 1350L
            else -> 450L
        }
        ProductionMenu.find(frame,mask)?.let { slots ->
            val selected = if (task==VisionTask.WHEAT) null else MachineVision.detect(frame,mask,slots).singleOrNull()?.label
            report = pause(Fix.PRODUCTION_MENU).copy(menu=selected)
            return report
        }
        FieldMenu.find(frame,mask)?.let {
            report = pause(Fix.FIELD_MENU).copy(controls=it)
            return report
        }
        val dense = Scene.from(frame,mask,null,true)
        val first = keys.entries.isEmpty()
        val matched = if (first) Motion(FarmPose(),0,0.0) else {
            val guided = prediction?.let { keys.find(it) { dense } }
            guided ?: keys.find(null) { dense } ?: return pause(Fix.LOCATING)
        }
        val fix = matched.pose
        if (fix.scale !in .35..3.0 || abs(fix.x)>=100 || abs(fix.y)>=100) return pause(Fix.LOCATING)
        pose = fix
        val raw = VisionCore.detect(frame,mask,task,checkMenu=false)
        if (first || !moving) keys.add(fix,dense,raw.objects)
        if (keys.entries.isEmpty()) return pause(Fix.LOCATING)
        val scan = if (task!=VisionTask.WHEAT && !warm) raw.copy(objects=classify(frame,raw.objects)) else raw
        val stable = memory.observe(scan,fix,time) { it.visible(frame,mask) }
        quiet = if (moving) 0 else quiet+1
        val ready = !first && (stable.objects.isNotEmpty() || (scan.objects.isEmpty() && quiet>0))
        // Don't persist a provisional origin until the image itself has been re-identified.
        val atlas = if (first) report.atlas else memory.snapshot(keys.entries)
        report = if (ready) VisionReport(Fix.TRACKED,atlas,fix,stable,frame,time,matched.votes,matched.error)
            else VisionReport(Fix.CHECKING,atlas,fix)
        return report
    }
}
