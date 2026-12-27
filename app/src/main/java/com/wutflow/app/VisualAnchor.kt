package com.wutflow.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A bounded set of stable edge descriptors, in the capture pose. No bitmaps or gesture traces. */
internal class VisualAnchor(val pose: FarmPose, val candidates: Scene, val nearby: Scene,
                           val automatic: Set<Int>, val enabled: Set<Int> = automatic,
                           val key: String = java.util.UUID.randomUUID().toString(),
                           val examples: List<ByteArray> = emptyList()) {
    fun withExamples(samples: List<ByteArray>) = VisualAnchor(pose,candidates,nearby,automatic,enabled,key,samples)
    val edges = Scene(candidates.w,candidates.h,candidates.points.filterIndexed { i,_ -> i in enabled })
    val usable get() = edges.points.size >= Scene.MIN_VOTES
    val quality get() = minOf(100,edges.points.size*100/24)
    fun mask(keep: Set<Int>): VisualAnchor? {
        if (keep.size < Scene.MIN_VOTES || !keep.all { it in candidates.points.indices }) return null
        val ref = VisualAnchor(pose,candidates,nearby,automatic,keep.toSet(),key,examples)
        val points = ref.edges.points
        return ref.takeIf { points.maxOf { p -> p.x }-points.minOf { p -> p.x } >= 14 &&
            points.maxOf { p -> p.y }-points.minOf { p -> p.y } >= 9 }
    }
    fun encode(): ByteArray {
        val stream = ByteArrayOutputStream()
        DataOutputStream(stream).use { out ->
            out.writeInt(2)
            out.writeUTF(key)
            out.writeInt(edges.w)
            out.writeInt(edges.h)
            out.writeDouble(pose.x)
            out.writeDouble(pose.y)
            out.writeDouble(pose.scale)
            for (list in listOf(candidates.points,nearby.points)) {
                out.writeInt(list.size)
                for (feature in list) {
                    out.writeShort(feature.x)
                    out.writeShort(feature.y)
                    for (sample in feature.samples) out.writeByte(sample)
                }
            }
            for (i in candidates.points.indices) {
                out.writeBoolean(i in automatic)
                out.writeBoolean(i in enabled)
            }
            require(examples.size <= 5)
            out.writeByte(examples.size)
            for (vector in examples) {
                require(vector.size == ObjectFeatures.SIZE)
                out.write(vector)
            }
        }
        return stream.toByteArray()
    }

    companion object {
        private const val LIMIT = 48
        fun decode(bytes: ByteArray): VisualAnchor = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            require(version in 1..2)
            val key = input.readUTF()
            val w = input.readInt()
            val h = input.readInt()
            val pose = FarmPose(input.readDouble(),input.readDouble(),input.readDouble())
            require(w in 1..1024 && h in 1..w && pose.scale in .35..3.0 && abs(pose.x)<100 && abs(pose.y)<100)
            fun readScene(): Scene {
                val count = input.readInt()
                require(count in 0..LIMIT*2)
                return Scene(w,h,List(count) {
                    val x = input.readUnsignedShort()
                    val y = input.readUnsignedShort()
                    require(x < w && y < h)
                    Feature(x,y,IntArray(25) { input.readUnsignedByte() })
                })
            }
            val all = readScene()
            val other = readScene()
            val auto = mutableSetOf<Int>()
            val keep = mutableSetOf<Int>()
            for (i in all.points.indices) {
                if (input.readBoolean()) auto.add(i)
                if (input.readBoolean()) keep.add(i)
            }
            val size = if (version == 2) input.readUnsignedByte() else 0
            require(size <= 5)
            val samples = List(size) { ByteArray(ObjectFeatures.SIZE).also { input.readFully(it) } }
            require(input.available() == 0 && (keep.size >= Scene.MIN_VOTES || all.points.isEmpty()))
            VisualAnchor(pose,all,other,auto,keep,key,samples)
        }

        /** Only use the perimeter of the user-sized footprint. Reject points that changed between
         * three to five clean frames (animals, foliage and tools) and features concentrated at one corner. */
        fun learn(farm: FarmPlan, cell: FarmCell, pose: FarmPose, frames: List<Scene>): VisualAnchor? {
            if (frames.size !in 3..5) return null
            val latest = frames.last()
            val earlier = frames.dropLast(1)
            val item = farm.places[cell] ?: return null
            val geometry = AnchorGeometry.from(farm,cell,pose,latest.w,latest.h) ?: return null
            val crop = geometry.crop
            val context = geometry.context
            if (earlier.any { it.w != latest.w || it.h != latest.h }) return null
            val perimeter = mutableListOf<Feature>()
            val inner = mutableListOf<Feature>()
            val nearby = mutableListOf<Feature>()
            for (p in latest.points) {
                if (p.x !in context.x until context.x+context.width || p.y !in context.y until context.y+context.height) continue
                if (!earlier.all { frame -> frame.points.any { prior ->
                    abs(prior.x-p.x) <= 1 && abs(prior.y-p.y) <= 1 &&
                        p.samples.indices.sumOf { abs(p.samples[it]-prior.samples[it]) } <= 25*9
                } }) continue
                val point = CalibrationPoint((p.x*1e6/latest.w).roundToInt(),(p.y*1e6/latest.h).roundToInt())
                val (x,y) = farm.coordinates(point,pose)
                val dist = item.border(cell,x,y)
                when {
                    dist < -.16 -> nearby.add(p)
                    dist <= (if (item.kind == Place.PLOT) .12 else .36) -> perimeter.add(p)
                    else -> inner.add(p)
                }
            }
            if (perimeter.size < Scene.MIN_VOTES ||
                perimeter.maxOf { it.x }-perimeter.minOf { it.x } < crop.width*.4 ||
                perimeter.maxOf { it.y }-perimeter.minOf { it.y } < crop.height*.4) return null
            fun sample(points: List<Feature>): List<Feature> {
                val n = minOf(points.size,LIMIT)
                return List(n) { points[it*points.size/n] }
            }
            val auto = sample(perimeter)
            return VisualAnchor(pose, Scene(latest.w,latest.h,auto+sample(inner)),
                Scene(latest.w,latest.h,sample(nearby)),auto.indices.toSet())
        }
    }
}

internal enum class CalibrationLevel { LOCAL, MULTIPLE, RELOCATED, TRACKED, PENDING, LOST, CONFLICT }
internal data class AnchorVote(val pose: FarmPose, val weight: Int, val unique: Boolean, val matches: Int, val key: String? = null, val fixed: Boolean = false)
internal data class AnchorFix(val pose: FarmPose?, val count: Int, val level: CalibrationLevel, val accepted: List<AnchorVote> = emptyList())

/** All accepted corrections change one camera transform. Object coordinates are immutable. */
internal object AnchorConsensus {
    fun resolve(votes: List<AnchorVote>, prediction: FarmPose?, width: Int, height: Int): AnchorFix {
        fun error(a: FarmPose, b: FarmPose): Double {
            val shift = a.inverse().then(b)
            return hypot((shift.x+(shift.scale-1)/2)*width,(shift.y+(shift.scale-1)/2)*height)
        }
        fun agrees(a: FarmPose,b: FarmPose) = abs(a.scale/b.scale-1) <= .065 && error(a,b) <= height*.035
        if (votes.isEmpty()) return AnchorFix(null,0,CalibrationLevel.TRACKED)
        val group = votes.map { a -> votes.filter { agrees(a.pose,it.pose) } }
            .maxBy { set -> set.sumOf { it.weight } }
        val support = group.sumOf { it.weight }
        if (support*2 <= votes.sumOf { it.weight } ||
            (group.size == 1 && votes.size > 1 && votes.any { it !in group && it.weight >= 5 }))
            return AnchorFix(null,0,CalibrationLevel.CONFLICT)
        val strongest = group.maxBy { it.weight }
        val local = prediction != null && agrees(prediction,strongest.pose)
        // A single movable object can give exactly the same pixels as a translated camera.
        // Its many edge matches are one observation, even across several stationary frames.
        if (!local && group.none { it.fixed }) {
            val independent = group.distinctBy { it.key ?: it }
            if (independent.size < 2 || strongest.weight < 4 || independent.none { it.unique && it.matches >= 8 })
                return AnchorFix(null,0,if (prediction == null) CalibrationLevel.PENDING else CalibrationLevel.CONFLICT)
        }
        if (group.size == 1 && support < 4) return AnchorFix(null,0,CalibrationLevel.TRACKED)
        val pose = FarmPose(group.sumOf { it.pose.x*it.weight }/support,
            group.sumOf { it.pose.y*it.weight }/support,group.sumOf { it.pose.scale*it.weight }/support)
        val level = when {
            prediction == null -> CalibrationLevel.RELOCATED
            group.size > 1 || !local -> CalibrationLevel.MULTIPLE
            else -> CalibrationLevel.LOCAL
        }
        return AnchorFix(pose,group.size,level,group)
    }
}

/** Local search uses only the expected footprint. Broaden the search on loss or disagreement.
 * Limit work per tick and rotate through large registries. */
internal class AnchorSearch {
    private var cursor = 0

    fun find(farm: FarmPlan, frame: HarvestFrame, prediction: FarmPose?, mask: FrameMask?,
             overlay: BooleanArray?, wide: Boolean): List<AnchorVote> {
        val items = farm.landmarks.entries
        if (items.isEmpty()) return emptyList()
        val w = frame.w
        val h = frame.h
        val candidates = items.mapNotNull { (cell,obj) ->
            val region = if (wide || prediction == null) null else {
                val corners = prediction.project(obj.footprint(farm.field,cell)).corners
                val left = (corners.minOf { it.x } * w.toDouble()/1e6).roundToInt()
                val right = (corners.maxOf { it.x } * w.toDouble()/1e6).roundToInt()
                val top = (corners.minOf { it.y } * h.toDouble()/1e6).roundToInt()
                val bottom = (corners.maxOf { it.y } * h.toDouble()/1e6).roundToInt()
                if (right < 0 || left >= w || bottom < 0 || top >= h) return@mapNotNull null
                val pad = maxOf(22,maxOf(right-left,bottom-top)/4)
                FrameMask(left-pad,top-pad,right+pad,bottom+pad)
            }
            obj to region
        }.sortedByDescending { it.first.kind.weight }
        if (candidates.isEmpty()) return emptyList()
        val count = minOf(if (wide) 12 else 6,candidates.size)
        val batch = List(count) { candidates[(cursor+it)%candidates.size] }
        cursor = (cursor+count)%candidates.size
        val regions = batch.mapNotNull { it.second }
        val window = if (regions.isEmpty()) null else FrameMask(regions.minOf { it.left },regions.minOf { it.top },
            regions.maxOf { it.right },regions.maxOf { it.bottom })
        val scene = Scene.from(frame,mask,overlay,dense=true,region=window)
        return batch.mapNotNull { (obj,_) ->
            val ref = obj.anchor ?: return@mapNotNull null
            val expected = if (wide || prediction == null) null else ref.pose.inverse().then(prediction)
            val context = ref.nearby.match(scene,landmark=true,near=expected)
            val motion = ref.edges.match(scene,landmark=true,near=context?.pose ?: expected) ?: return@mapNotNull null
            val agreement = context?.pose?.inverse()?.then(motion.pose)
            if (agreement != null && (abs(agreement.scale-1) > .06 ||
                hypot((agreement.x+(agreement.scale-1)/2)*w,(agreement.y+(agreement.scale-1)/2)*h) > h*.035))
                return@mapNotNull null
            val unique = obj.kind.distinct || (obj.kind.weight >= 5 && context != null && context.votes >= 8)
            AnchorVote(ref.pose.then(motion.pose),obj.kind.weight,unique,motion.votes,ref.key)
        }
    }
}
