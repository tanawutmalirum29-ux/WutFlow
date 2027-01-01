package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Measured diamonds, not assumed screen positions. The six detected mouths
 * establish the rail axes; each expected diamond must have a small bright
 * connected component on the outside of the cushion. Coordinates in table
 * units are retained separately from raw pixels and inferred grid lines. */
internal data class SurveyDiamond(val rail:Int,val step:Int,val point:V)
internal data class BoardSurvey(val table:Bounds,val pockets:List<V>,val diamonds:List<SurveyDiamond>,
                                val columns:List<Double>,val rows:List<Double>,val width:Int,val height:Int,
                                val refined:Set<String> = emptySet()) {
    val complete get()=diamonds.size==18

    // The solo editor can cover the top rail. The six lower marks give
    // every non-pocket column. Both sides must independently give every row.
    // Keep complete and the exported measurements strictly observational.
    val supportsLab:Boolean get() {
        if(complete)return true
        if(diamonds.size !in 12..17 || PoolMouths.read(pockets)?.recessed!=true)return false
        val lower=diamonds.filter{it.rail==1}
        if(lower.map{it.step}.toSet()!=setOf(1,2,3,5,6,7))return false
        for(rail in 2..3) {
            if(diamonds.filter{it.rail==rail}.map{it.step}.toSet()!=setOf(1,2,3))return false
        }
        // Do not accept a nominal line substituted for an inconsistent mark.
        return diamonds.all { mark->
            val q=table.point(mark.point.x,mark.point.y)
            when(mark.rail) {
                0,1 -> abs(q.x-mark.step*.25)<=.025
                2,3 -> abs(q.y-mark.step*.25)<=.015
                else -> false
            }
        }
    }
    fun cell(p:V):String? {
        if(p.x !in columns.first()..columns.last() || p.y !in rows.first()..rows.last()) return null
        val c=columns.indexOfFirst{it>p.x}.let{if(it<0)8 else it}
        val r=rows.indexOfFirst{it>p.y}.let{if(it<0)4 else it}
        return "${'A'+c-1}$r"
    }
    fun replaces(old:JSONObject?):Boolean {
        if(old==null || old.optInt("measured_count")<diamonds.size)return true
        val resolution=old.optJSONArray("resolution") ?: return true
        if(resolution.optInt(0)!=width || resolution.optInt(1)!=height)return true
        val cloth=old.optJSONArray("cloth_px") ?: return true
        return listOf(table.l,table.t,table.r,table.b).withIndex().any{(i,v)->abs(v-cloth.optInt(i,v))>3}
    }
    fun json()=JSONObject().put("schema",1).put("source","real_screen")
        .put("resolution",JSONArray(listOf(width,height)))
        .put("cloth_px",JSONArray(listOf(table.l,table.t,table.r,table.b)))
        .put("pockets_uv",JSONArray(pockets.map{it.xy()}))
        .put("diamonds",JSONArray(diamonds.map{d->JSONObject().put("rail",d.rail).put("step",d.step)
            .put("pixel",JSONArray(listOf(d.point.x.rounded(),d.point.y.rounded())))
            .put("uv",table.point(d.point.x,d.point.y).xy())}))
        .put("columns_uv",JSONArray(columns.map{(it/2).rounded()}))
        .put("rows_uv",JSONArray(rows.map{it.rounded()}))
        .put("measured_count",diamonds.size).put("complete",complete)
        .put("rail_counts",JSONArray((0..3).map{r->diamonds.count{it.rail==r}}))
        .put("supported_grid",true)
    companion object {
        fun read(f:Pixels,d:Detection):BoardSurvey? {
            val t=d.table
            if(t.h<100 || t.w<180 || PoolMouths.read(d.pockets)==null)return null
            val holes=PoolPhysics.pockets.map{p->d.pockets.minBy{(it-p).length()}}
            val px=holes.map{GuideInk.pixel(t,it)}
            val hits=mutableListOf<SurveyDiamond>()
            // PoolPhysics pocket order: TL, TM, TR, BL, BM, BR.
            val rails=listOf(Triple(0,2,V(0.0,-1.0)),Triple(3,5,V(0.0,1.0)),
                Triple(0,3,V(-1.0,0.0)),Triple(2,5,V(1.0,0.0)))
            rails.forEachIndexed{rail,(a,b,out)->
                val count=if(rail<2)8 else 4
                val axis=(px[b]-px[a]).unit()
                for(step in 1 until count) {
                    if(rail<2 && step==4)continue // middle pocket
                    val expected=px[a]+(px[b]-px[a])*(step.toDouble()/count)
                    diamond(f,t,expected,axis,out)?.let{hits+=SurveyDiamond(rail,step,it)}
                }
            }
            // A recording/privacy mask or floating strip can cover an
            // entire long rail. An independently measured opposite rail
            // plus both short rails still establishes both axes. Never
            // count the masked diamonds as observed.
            val counts=rails.indices.map{r->hits.count{it.rail==r}}
            if(!(counts[0]>=3 && counts[1]>=3 || max(counts[0],counts[1])>=4) ||
                counts[2]<2 || counts[3]<2)return null
            fun axisLines(count:Int,long:Boolean):List<Double> {
                val max=if(long)2.0 else 1.0
                return (0..count).map{ i->
                    if(i==0)0.0 else if(i==count)max else {
                        val observed=hits.filter{(it.rail<2)==long && it.step==i}.map{
                            val n=t.point(it.point.x,it.point.y)
                            if(long)n.x else n.y
                        }
                        val nominal=max*i/count
                        // Middle pocket is the known midline. Missing or
                        // inconsistent markers interpolate, not observations.
                        observed.average().takeIf{it.isFinite() && abs(it-nominal)<max*.035} ?: nominal
                    }
                }
            }
            return BoardSurvey(t,holes,hits.toList(),axisLines(PoolGrid.COLUMNS,true),
                axisLines(PoolGrid.ROWS,false),f.w,f.h)
        }

        private fun diamond(f:Pixels,t:Bounds,expected:V,axis:V,out:V):V? {
            val h=t.h.toDouble()
            val along=max(3,(h*.027).roundToInt())
            val depth=max(4,(h*.09).roundToInt())
            val center=expected+out*(h*.035)
            // Aligned rails: search only a small rectangle on the wooden rim.
            val rx=if(abs(axis.x)>.5)along else depth/2
            val ry=if(abs(axis.y)>.5)along else depth/2
            val l=max(1,center.x.roundToInt()-rx)
            val r=min(f.w-2,center.x.roundToInt()+rx)
            val top=max(1,center.y.roundToInt()-ry)
            val b=min(f.h-2,center.y.roundToInt()+ry)
            if(l>r || top>b)return null
            fun bright(x:Int,y:Int):Boolean {
                val p=f[x,y];val red=p shr 16 and 255;val g=p shr 8 and 255;val blue=p and 255
                return minOf(red,g,blue)>=125 && maxOf(red,g,blue)-minOf(red,g,blue)<=65
            }
            val ww=r-l+1
            val seen=BooleanArray(ww*(b-top+1))
            var best:V?=null
            var bestScore=Double.POSITIVE_INFINITY
            for(y in top..b)for(x in l..r){
                val k=(y-top)*ww+x-l
                if(seen[k] || !bright(x,y))continue
                val q=ArrayDeque<Int>();q.add(k);seen[k]=true
                var n=0;var sx=0.0;var sy=0.0
                var x0=x;var x1=x;var y0=y;var y1=y
                while(q.isNotEmpty()){
                    val at=q.removeFirst();val xx=l+at%ww;val yy=top+at/ww
                    n++;sx+=xx;sy+=yy;x0=min(x0,xx);x1=max(x1,xx);y0=min(y0,yy);y1=max(y1,yy)
                    for(ny in max(top,yy-1)..min(b,yy+1))for(nx in max(l,xx-1)..min(r,xx+1)){
                        val j=(ny-top)*ww+nx-l
                        if(!seen[j] && bright(nx,ny)){seen[j]=true;q.add(j)}
                    }
                }
                val side=max(x1-x0+1,y1-y0+1)
                if(n<2 || side>max(4.0,h*.025) || min(x1-x0+1,y1-y0+1)*2<side || n<side*side*.25)continue
                val p=V(sx/n,sy/n)
                if((p-expected dot out) !in h*.003..h*.09)continue
                val score=abs((p-expected) dot axis)+abs((p-center) dot out)*.5
                if(score<bestScore){best=p;bestScore=score}
            }
            return best
        }
    }
}

/** Coverage means real recorded shot with an observed origin and a confirmed
 * resting left power bar, not merely dragging a ball into a square. */
internal class BoardSurveyCoverage {
    private val visited=linkedSetOf<String>()
    val count get()=visited.size
    fun observe(grid:BoardSurvey,record:JSONObject?,gaugeRest:Boolean) {
        if(record==null || !gaugeRest ||
            record.optString("failed_cases")!="none" || !record.has("actual_results") ||
            (record.optJSONObject("stroke")?.optDouble("pull",0.0) ?: 0.0)<.035)return
        val balls=record.optJSONObject("observations")?.optJSONArray("balls") ?: return
        val cue=(0 until balls.length()).mapNotNull{balls.optJSONArray(it)}
            .singleOrNull{it.optInt(0,-1)==0 && it.optDouble(4,0.0)>=.74} ?: return
        val x=cue.optDouble(1,Double.NaN)*2
        val y=cue.optDouble(2,Double.NaN)
        val cell=grid.cell(V(x,y)) ?: return
        record.put("survey_start_cell",cell)
        visited+=cell
    }
}
