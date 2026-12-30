package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.*

/** Only independently measured, continuously identified ball runs may
 * contribute evidence. Derive the target values from observed coordinates
 * and times, not from roll_predictions' predicted speed, path or endpoint. */
internal object PoolExpertEvidence {
    private data class P(val ms:Int,val p:V)
    private fun velocity(points:List<P>):Pair<V,Double>? {
        if(points.size<4 || points.zipWithNext().any { (a,b)->b.ms-a.ms !in 10..180 })return null
        val t=points.map { it.ms/1000.0 };val mean=t.average()
        val variance=t.sumOf { (it-mean)*(it-mean) }
        if(variance<.005)return null
        var cov=V.ZERO
        for(i in points.indices)cov+=points[i].p*(t[i]-mean)
        val v=cov*(1/variance)
        val centre=points.fold(V.ZERO){sum,p->sum+p.p}*(1.0/points.size)
        if(points.indices.any { i->(points[i].p-centre-v*(t[i]-mean)).length()>.012 }) return null
        return v to mean
    }
    fun extract(record:JSONObject):List<ExpertExample> {
        if(record.optString("source")!="observation")return emptyList()
        val rolls=record.optJSONArray("roll_predictions") ?: return emptyList()
        val path=record.optJSONArray("trajectories") ?: return emptyList()
        val output=mutableListOf<ExpertExample>()
        for(i in 0 until rolls.length()) {
            val row=rolls.getJSONObject(i)
            if(row.optString("status")!="MEASURED")continue
            val ball=row.getInt("ball")
            if (ball !in 0..15) continue // anonymous motion is display-only
            val from=row.getInt("ms")
            val stop=row.getInt("stop_ms")
            val points=(0 until path.length()).map { path.getJSONArray(it) }
                .filter { it.getInt(1)==ball && it.getInt(0) in (from-200).coerceAtLeast(0)..stop }
                .map { P(it.getInt(0),V(it.getDouble(2)*2,it.getDouble(3))) }
            if(points.size<9 || points.zipWithNext().any { (a,b)->b.ms-a.ms !in 10..180 })continue
            // Actual rail reversal, identified from coordinates, not predicted rails.
            var rebound=false
            for(edge in 0..3) {
                val axis=if(edge<2)0 else 1
                fun component(v:V)=if(axis==0)v.x else v.y
                fun tangent(v:V)=if(axis==0)v.y else v.x
                val sign=if(edge==1 || edge==3)1 else -1
                val boundary=if(edge==1)2.0 else if(edge==3)1.0 else 0.0
                val possible=(4 until points.size-4).filter { j->
                    abs(component(points[j].p)-boundary)<.06 &&
                        sign*component(points[j].p-points[j-3].p)>.025 &&
                        sign*component(points[j+4].p-points[j].p)<-.015
                }
                val j=possible.minByOrNull { abs(component(points[it].p)-boundary) } ?: continue
                val (a,ta)=velocity(points.subList(j-4,j)) ?: continue
                val (b,tb)=velocity(points.subList(j+1,j+5)) ?: continue
                val at=points[j].ms/1000.0
                val av=a.length();val bv=b.length()
                if(av<.06 || bv<.025)continue
                val before=a*((av-PoolPhysics.ROLL_DRAG*(at-ta)).coerceAtLeast(0.0)/av)
                val after=b*((bv+PoolPhysics.ROLL_DRAG*(tb-at))/bv)
                val normal=abs(component(before))
                if(normal<.06 || component(before)*component(after)>=0)continue
                val speed=before.length()
                val incidence=normal/speed
                output+=ExpertExample(ExpertKind.NORMAL,ball,speed,incidence,abs(component(after))/normal)
                if(abs(tangent(before))>.04 && tangent(before)*tangent(after)>0)
                    output+=ExpertExample(ExpertKind.TANGENT,ball,speed,incidence,abs(tangent(after)/tangent(before)))
                rebound=true
            }
            if(rebound)continue
            // Estimate deceleration from separated, clear measured windows.
            // A direction change or contact is not an eligible straight run.
            val moving=points.takeWhile { p->p.ms<stop-300 }
            if(moving.size<12)continue
            val a=velocity(moving.take(5)) ?: continue
            val b=velocity(moving.takeLast(5)) ?: continue
            if(b.second-a.second<.6 || a.first.length()<.10 || b.first.length()<.025)continue
            val axis=a.first.unit()
            if((axis dot b.first.unit())<.985 || moving.any { abs((it.p-moving.first().p) dot axis.normal())>.014 })continue
            val measured=(a.first.length()-b.first.length())/(b.second-a.second)
            output+=ExpertExample(ExpertKind.DRAG,ball,a.first.length(),0.0,measured)
        }
        return output.filter { it.valid() }
    }
}
