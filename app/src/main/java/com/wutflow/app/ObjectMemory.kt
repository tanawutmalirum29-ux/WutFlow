package com.wutflow.app

import kotlin.math.hypot

internal data class ViewSample(val zoom: Double, val look: Appearance)
internal data class OldPosition(val box: ObjectBox, val until: Long)
internal data class RememberedObject(
    val id: Int, val world: ObjectBox, val screen: ObjectBox, val label: Identity?,
    val state: WheatVisualState, val score: Int, val seen: Long,
    val views: List<ViewSample>, val moves: List<OldPosition> = emptyList()
) {
    fun distance(look: Appearance) = views.minOf { it.look.distance(look) }
}

internal data class ObjectAtlas(val objects: List<RememberedObject> = emptyList(),
                                val keys: List<SceneKey> = emptyList()) {
    fun neighbors(item: RememberedObject) = objects.asSequence().filter { it.id!=item.id }
        .sortedBy { hypot(it.world.cx-item.world.cx,it.world.cy-item.world.cy) }.take(3).map { it.id }.toList()

    companion object {
        const val LIMIT = 512
        const val UNKNOWN_LIMIT = 128
    }
}

/** Positions in the atlas are independent of the current screen. Never promote a position,
 * class, state or move on one observation, and never infer deletion from absence. */
internal class ObjectMemory(initial: ObjectAtlas) {
    private val items = initial.objects.associateByTo(linkedMapOf()) { it.id }
    private var nextId = (items.keys.maxOrNull() ?: 0)+1
    private var previous = emptyList<Detection>()
    private var priorTool = false
    private var priorSeed = false

    fun interrupt() {
        previous = emptyList()
        priorTool = false
        priorSeed = false
    }

    fun snapshot(keys: List<SceneKey>) = ObjectAtlas(items.values.toList(),keys)

    fun observe(scan: VisionScan, pose: FarmPose, now: Long, visible: (ObjectBox)->Boolean): VisionScan {
        val inverse = pose.inverse()
        val world = scan.objects.map { it.copy(box=it.box.transform(inverse)) }
        val prior = previous.toMutableList()
        previous = world
        val stable = world.filter { current ->
            val match = prior.filter { it.label?.id==current.label?.id &&
                it.label?.state==current.label?.state && it.state==current.state &&
                it.box.iou(current.box)>.58 && it.look.distance(current.look)<20 }
            match.size==1 && prior.remove(match.single())
        }
        val candidates = items.values.toList()
        val used = mutableSetOf<Int>()
        val result = mutableListOf<Detection>()
        for (obs in stable) {
            val box = obs.box
            val screen = box.transform(pose)
            val nearby = candidates.filter { it.world.iou(box)>.32 }
            val same = nearby.filter {
                when {
                    it.label==null || obs.label==null -> it.distance(obs.look)<18
                    it.label.kind.plot && obs.plot -> true // changing ground, same plot
                    else -> it.label.id==obs.label.id
                }
            }
            // Competing locations, a merged patch or a classification conflict cannot create a new ID.
            var item = same.singleOrNull()
            var ambiguous = nearby.isNotEmpty() && (nearby.size!=1 || item==null)
            var moved = false
            if (nearby.isEmpty() && obs.label!=null && !obs.plot) {
                val twins = candidates.filter { it.label?.id==obs.label.id && it.distance(obs.look)<9 }
                val absent = twins.filter { priorItem -> world.none { it.box.iou(priorItem.world)>.2 } }
                val old = twins.singleOrNull()
                if (absent.isNotEmpty() && old==null) ambiguous = true
                if (old!=null && absent.isNotEmpty()) {
                    // Moving a unique object needs independent camera evidence and both sites visible.
                    if (visible(old.world.transform(pose)) &&
                        world.count { it.label?.id==obs.label.id }==1 &&
                        old.world.width/box.width in .8..1.25 && old.world.height/box.height in .8..1.25) {
                        item = old
                        moved = true
                    } else ambiguous = true
                }
            }
            if (item!=null && (item.id in used || stable.count { it.box.iou(item.world)>.32 }>1)) ambiguous = true
            val full = items.size>=ObjectAtlas.LIMIT ||
                (obs.label==null && items.values.count { it.label==null }>=ObjectAtlas.UNKNOWN_LIMIT)
            if (ambiguous || (item==null && full)) {
                result += obs.copy(box=screen,label=null,state=WheatVisualState.UNKNOWN,score=0)
                continue
            }
            val id = item?.id ?: nextId++
            used += id
            // Uncertain re-observations never overwrite a known type, or borrow its name for the live UI.
            if (obs.label!=null || item?.label==null) {
                val oldViews = item?.views.orEmpty()
                val add = oldViews.none { kotlin.math.abs(it.zoom/pose.scale-1)<.08 && it.look.distance(obs.look)<12 }
                val views = if (add) (oldViews+ViewSample(pose.scale,obs.look)).takeLast(3) else oldViews
                val history = if (moved && item!=null) (item.moves+OldPosition(item.world,now)).takeLast(4)
                    else item?.moves.orEmpty()
                // Avoid drift from repeated rounding and writes for unchanged frames.
                if (item==null || moved || add || item.label!=obs.label || item.state!=obs.state ||
                    now-item.seen>=30_000 || item.screen.iou(screen)<.85) {
                    val position = if (item==null || moved) box else item.world
                    items[id] = RememberedObject(id,position,screen,obs.label,obs.state,obs.score,now,views,history)
                }
            }
            result += obs.copy(box=screen,id=id)
        }
        val verified = VisionScan(result,scan.sickle && priorTool,scan.seed && priorSeed)
        priorTool = scan.sickle
        priorSeed = scan.seed
        return verified
    }
}
