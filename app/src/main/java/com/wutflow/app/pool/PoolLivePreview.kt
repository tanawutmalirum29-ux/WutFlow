package com.wutflow.app.pool

/** Phase 02: a prediction-only transaction on one observed table. This
 * never changes tracker state, the installed model, gestures or a shot log. */
internal data class LivePreviewInput(val frame:FocusFrame,val percent:Int) {
    init { require(percent in 1..100) }
    val id get()=frame.index
    companion object {
        fun readable(d:Detection):Boolean = d.ui.manualAimRest() &&
            !d.ui.aimOnly && !d.packed && !d.missingBlockers &&
            d.balls.size in 1..16 && d.balls.none { it.remembered } &&
            d.balls.count { it.number==0 && it.confidence>=.74 }==1 &&
            PoolMouths.read(d.pockets)!=null && PoolFocus.previewHeading(d)?.isFinite()==true
    }
}
internal data class LivePreviewResult(val input:LivePreviewInput,val profile:PoolPhysicsProfile,
    val original:BoardPlan?,val experimental:BoardPlan?) {
    val complete get()=original?.contactOnly==false && experimental?.contactOnly==false
}
internal class PoolLivePreview {
    private var originalKey:Triple<FocusFrame,Int,String>?=null
    private var original:BoardPlan?=null
    /** All work runs away from capture. Reuse only exact input geometry,
     * frame, force and base profile; the experimental solve has no shared cache. */
    fun calculate(input:LivePreviewInput,base:PoolPhysicsSnapshot,test:PoolPhysicsSnapshot):LivePreviewResult {
        val f=input.frame
        val d=f.detection
        require(LivePreviewInput.readable(d))
        val key=Triple(f,input.percent,base.profile.digest)
        if (originalKey!=key) {
            original=PoolPreview(base.model).update(d,input.percent,null,base.pulls(),f.pixels,exact=true)?.board
            originalKey=key
        }
        val candidate=if(base.profile.digest==test.profile.digest) original
            else PoolPreview(test.model).update(d,input.percent,null,test.pulls(),f.pixels,exact=true)?.board
        return LivePreviewResult(input,test.profile,original,candidate)
    }
}

/** Local edits are reusable for a future remote command dispatcher. History
 * is value-based, and each restored experiment is assigned a fresh revision. */
internal class PoolLiveEdits(private val lab:PoolLiveLab) {
    val base=lab.snapshot()
    val original get()=lab.original
    fun snapshot()=lab.snapshot()
    private val past=ArrayDeque<Map<String,Double>>()
    private val future=ArrayDeque<Map<String,Double>>()
    private fun changes(profile:PoolPhysicsProfile=snapshot().profile)=PoolParameter.writable
        .filter { it.value(profile.model).toBits()!=it.value(base.model).toBits() }
        .associate { it.id to it.value(profile.model) }
    private var saved=lab.saved?.let(::changes)
    val hasSaved get()=saved!=null
    val rejectedSave get()=lab.rejectedSave
    val canUndo get()=past.isNotEmpty()
    val canRedo get()=future.isNotEmpty()
    private fun restore(values:Map<String,Double>) {
        lab.reset()
        if(values.isNotEmpty())lab.edit(values)
    }
    fun set(id:String,value:Double) {
        val p=PoolParameter.lookup(id)
        val normalized=p.normalize(value)
        if(p.value(snapshot().model)==normalized)return
        val before=changes()
        lab.edit(mapOf(id to normalized))
        past.addLast(before);future.clear()
    }
    fun reset() { val before=changes(); if(before.isEmpty())return
        past.addLast(before);future.clear();lab.reset()
    }
    fun undo() { if(!canUndo)return
        future.addLast(changes());restore(past.removeLast())
    }
    fun redo() { if(!canRedo)return
        past.addLast(changes());restore(future.removeLast())
    }
    fun resumeSaved() {
        val values=saved ?: return
        past.addLast(changes());future.clear();restore(values)
    }
    fun saved(profile:PoolPhysicsProfile) { saved=changes(profile) }
}
