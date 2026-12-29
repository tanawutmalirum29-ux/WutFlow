package com.wutflow.app

import kotlin.math.hypot

/** One search for the selected slot. A successful Android callback does not
 * prove movement. Compare clean frames before planning another gesture. */
internal class WheatSearch(private val template:FarmLayoutTemplate,private val target:LayoutPoint) {
    enum class Status { SCANNING, LANDMARKS, NO_GRASS, SEARCH_PAN, TARGET_PAN, CHECK_PAN,
        NO_MOTION, WRONG_WAY, LIMIT, VERIFY_BED, NOT_READY, UNREADABLE }

    data class Reading(
        val step:WheatMapNavigator.Step, val status:Status,
        val landmarks:List<ScanMatch> = emptyList(),
        val beds:List<WheatObservation> = emptyList(),
        val selected:WheatObservation? = null,
        val anchors:Int=0, val motion:ScreenPan?=null, val projected:ScanBox?=null
    )

    private data class Pending(val frame:HarvestFrame,val delta:OverlayPoint,val fit:LayoutFit?)
    private var pending:Pending?=null
    val expectedDrag get()=pending?.delta
    private var stationary=0
    private var probes=0
    private var pans=0
    private var missed=0
    private var registration:LayoutFit?=null

    fun observe(f:HarvestFrame,mask:ScanBox?,matches:List<ScanMatch>,beds:List<WheatObservation>,
                choose:(List<WheatObservation>)->List<WheatBedChoice>):Reading {
        val previous=pending
        var motion:ScreenPan?=null
        if(previous!=null){
            motion=ScreenCameraMotion.estimate(previous.frame,f,mask,previous.delta)
            if(motion==null){
                val status=if(++stationary>=5)Status.NO_MOTION else Status.CHECK_PAN
                return Reading(WheatMapNavigator.Step.Inspect,status)
            }
            if(!aligned(previous.delta,motion))return Reading(WheatMapNavigator.Step.Inspect,Status.WRONG_WAY)
            registration=previous.fit?.moved(motion.dx,motion.dy)
            pending=null
            stationary=0
        }
        val seen=WheatMapNavigator.landmarks(template,matches,beds)
        val fit=WheatMapNavigator.readyFit(template,matches,f,beds,registration)
        // Even after a measured translation the map needs fresh supporting hits.
        registration=fit
        // A map-guided detection must never become an anchor for its own fit.
        val projected=fit?.let{MappedWheatVision.projection(target,it,f)}
        val initial=WheatMapNavigator.targetBed(beds,target,fit)
        // A detected crop fragment may overlap the mapped area but not
        // establish all cells. It must not prevent local edge recovery.
        val recovered=if(projected!=null && (initial==null || initial.choice==null))
            WheatSurvey.local(f,mask,projected,target.wheatShape) else null
        val visible=if(recovered==null || beds.any{it.choice!=null && it.field.shape==recovered.field.shape && it.box.sameObject(recovered.box)})beds else {
            val recoveredKnown=recovered.tiles.count{it!=WheatTile.UNKNOWN}
            beds.filterNot{bed -> bed.field.shape==recovered.field.shape && bed.box.sameObject(recovered.box) &&
                bed.choice==null && recoveredKnown>=bed.tiles.count{it!=WheatTile.UNKNOWN}}+recovered
        }
        val selected=WheatMapNavigator.targetBed(visible,target,fit)
        // Known mature non-wheat on this same visible bed vetoes wheat
        // harvest, even when yellow canopy fooled the tile-color heuristic.
        val choices=choose(visible).filterNot{choice->
            !choice.sowing && matches.any{m->
                m.label.category=="crop" && m.label.state=="ripe" && m.label.id!="crop.wheat" &&
                    m.score>=.90 && (m.layoutPoint?.slot==target.slot ||
                    m.box.sameObject(choice.field.bounds()))
            }
        }
        var step=WheatMapNavigator.decide(f,mask,target,fit,choices,matches,visible)
        if(fit!=null)missed=0 else if(++missed>=4 && seen.isNotEmpty()){
            step=WheatMapNavigator.explore(f,mask,template,target,matches,beds,probes)
        }
        val status=when(step){
            WheatMapNavigator.Step.Inspect->when {
                fit!=null -> Status.NO_GRASS
                seen.isEmpty() -> Status.SCANNING
                missed<4 -> Status.LANDMARKS
                probes>=4 -> Status.LIMIT
                else -> Status.NO_GRASS
            }
            WheatMapNavigator.Step.WaitForCrop->if(selected==null || WheatTile.UNKNOWN in selected.tiles)Status.UNREADABLE else Status.NOT_READY
            is WheatMapNavigator.Step.Found->Status.VERIFY_BED
            is WheatMapNavigator.Step.Pan->{
                if(pans>=8)return Reading(WheatMapNavigator.Step.Inspect,Status.LIMIT)
                pans++
                missed=0
                val a=step.points.first();val b=step.points.last()
                pending=Pending(f,OverlayPoint(b.x-a.x,b.y-a.y),fit)
                if(step.searching){probes++;Status.SEARCH_PAN}else Status.TARGET_PAN
            }
        }
        return Reading(step,status,seen.filter{it.label.category!="crop"},visible,selected,fit?.anchors?:0,motion,
            projected.takeIf{selected==null && status==Status.UNREADABLE})
    }

    companion object {
        fun aligned(delta:OverlayPoint,motion:ScreenPan):Boolean {
            val expected=hypot(delta.x.toDouble(),delta.y.toDouble())
            val actual=hypot(motion.dx.toDouble(),motion.dy.toDouble())
            val dot=delta.x*motion.dx+delta.y*motion.dy
            return expected>0 && actual in expected*.18..expected*1.8 && dot>=.90*expected*actual
        }
    }
}
