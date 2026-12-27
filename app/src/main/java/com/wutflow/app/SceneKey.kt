package com.wutflow.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.hypot

/** Bounded, private keyframes. Only sparse patches, never a screenshot or a touch path. */
internal class SceneKey(val pose: FarmPose, val scene: Scene) {
    fun bytes(): ByteArray = ByteArrayOutputStream().also { out ->
        DataOutputStream(out).use { stream ->
            stream.writeDouble(pose.x)
            stream.writeDouble(pose.y)
            stream.writeDouble(pose.scale)
            stream.writeInt(scene.w)
            stream.writeInt(scene.h)
            stream.writeInt(scene.points.size)
            for (p in scene.points) {
                stream.writeShort(p.x)
                stream.writeShort(p.y)
                for (n in p.samples) stream.writeByte(n)
            }
        }
    }.toByteArray()

    companion object {
        const val LIMIT = 12
        const val POINTS = 280
        fun read(bytes: ByteArray): SceneKey = DataInputStream(ByteArrayInputStream(bytes)).use { stream ->
            val pose = FarmPose(stream.readDouble(),stream.readDouble(),stream.readDouble())
            require(pose.scale in .35..3.0 && abs(pose.x)<100 && abs(pose.y)<100)
            val w = stream.readInt()
            val h = stream.readInt()
            val n = stream.readInt()
            require(w in 120..1024 && h in 100..w && n in 24..POINTS)
            val points = List(n) {
                val x = stream.readUnsignedShort()
                val y = stream.readUnsignedShort()
                require(x<w && y<h)
                Feature(x,y,IntArray(25) { stream.readUnsignedByte() })
            }
            require(stream.available()==0)
            SceneKey(pose,Scene(w,h,points))
        }
    }
}

internal class Keyframes(initial: List<SceneKey>) {
    var entries = initial.take(SceneKey.LIMIT)
        private set
    private var cursor = 0

    private fun distance(a: FarmPose,b: FarmPose): Double {
        val d = a.inverse().then(b)
        return hypot(d.x+(d.scale-1)*.5,d.y+(d.scale-1)*.5) + abs(d.scale-1)
    }
    fun add(plan: FarmPlan,pose: FarmPose,scene: () -> Scene) {
        if (entries.any { distance(it.pose,pose)<.32 }) return
        val source = scene()
        val points = source.points.filter { pt ->
            val c = plan.cellAt(CalibrationPoint((pt.x*1e6/source.w).toInt(),(pt.y*1e6/source.h).toInt()),pose)
            // Don't teach the changing wheat, or the very objects we may need to relocate.
            c !in plan.wheatCells && plan.owner(c)==null
        }
        if (points.size<48) return
        val n = minOf(points.size,SceneKey.POINTS)
        val sparse = Scene(source.w,source.h,List(n) { points[it*points.size/n] })
        val keep = if (entries.size<SceneKey.LIMIT) entries else entries.take(1)+entries.drop(2)
        entries = keep+SceneKey(pose,sparse)
    }

    fun find(prediction: FarmPose?,scene: () -> Scene): Motion? {
        if (entries.isEmpty()) return null
        val batch = if (prediction==null) {
            List(minOf(entries.size,2)) { entries[(cursor++)%entries.size] }
        } else entries.sortedBy { distance(it.pose,prediction) }.take(2).filter { distance(it.pose,prediction)<.7 }
        var best: Motion? = null
        for (key in batch) {
            val near = prediction?.let { key.pose.inverse().then(it) }
            val result = key.scene.match(scene(), near=near, distributed=true) ?: continue
            if (result.votes < 20 || result.error>1.35) continue
            val global = result.copy(pose=key.pose.then(result.pose))
            if (best!=null && distance(best.pose,global.pose)>.04) return null
            if (best==null || global.votes>best.votes) best = global
        }
        return best
    }
}
