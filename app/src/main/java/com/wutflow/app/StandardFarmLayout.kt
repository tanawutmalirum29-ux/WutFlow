package com.wutflow.app

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Fixed, camera-independent geometry. Coordinates are in one pen spacing.
 * A template is a location prior, never evidence that an object is present. */
internal data class LayoutPoint(val slot:String,val id:String,val name:String,val x:Double,val y:Double,
                                val w:Double,val h:Double) {
    val field get()=id=="plot.field"
}
internal data class FarmLayoutTemplate(val version:String,val points:List<LayoutPoint>) {
    init {
        require(version.matches(VERSION) && points.size in 2..80 && points.map { it.slot }.distinct().size==points.size)
        require(points.all { p -> p.slot.matches(Regex("[a-z0-9_-]{1,32}")) &&
            p.id.matches(Regex("[a-z][a-z0-9_]{0,31}\\.[a-z0-9_-]{1,48}")) &&
            p.name.length in 1..70 && p.name.none(Char::isISOControl) &&
            p.x.isFinite() && p.y.isFinite() && p.x in -40.0..40.0 && p.y in -40.0..40.0 &&
            p.w in .1..12.0 && p.h in .1..12.0 })
    }
    companion object {
        /** Initial fragment from the user's confirmed row of three pens and oven.
         * Silo and crop-bed locations are landmarks; crops are not fixed species.
         * The rest of the farm must be surveyed/exported rather than invented. */
        val starter=FarmLayoutTemplate("1.3.0",listOf(
            LayoutPoint("coop-1","animal.chicken","เล้าไก่ 1",0.0,0.0,1.48,1.27),
            LayoutPoint("coop-2","animal.chicken","เล้าไก่ 2",.89,.47,1.48,1.27),
            LayoutPoint("coop-3","animal.chicken","เล้าไก่ 3",1.78,.94,1.48,1.27),
            LayoutPoint("bakery","machine.bakery","เตาอบ",2.15,-.18,1.27,1.10),
            LayoutPoint("silo","building.silo","ไซโล",3.76,-1.02,.70,1.40),
            LayoutPoint("field-a","plot.field","แปลง A",-.85,.81,2.03,1.02),
            LayoutPoint("field-b","plot.field","แปลง B",.55,1.51,2.03,1.02),
            LayoutPoint("field-c","plot.field","แปลง C",-1.98,1.33,2.03,1.02),
            LayoutPoint("field-d","plot.field","แปลง D",-.57,2.07,2.03,1.02),
            LayoutPoint("field-e","plot.field","แปลง E",1.96,2.21,2.03,1.02),
            LayoutPoint("field-f","plot.field","แปลง F",.83,2.77,2.03,1.02),
            LayoutPoint("field-g","plot.field","แปลง G (ไม่เต็ม)",3.09,2.70,1.42,.57),
            LayoutPoint("field-h","plot.field","แปลง H",2.24,3.47,2.03,1.02)
        ))
        fun decode(bytes:ByteArray):FarmLayoutTemplate {
            val root=JSONObject(bytes.decodeToString())
            require(root.keys().asSequence().toSet()==setOf("schema","version","points") && root.getInt("schema")==1)
            val points=root.getJSONArray("points");require(points.length() in 2..80)
            return FarmLayoutTemplate(root.getString("version"),List(points.length()) { i ->
                val p=points.getJSONObject(i)
                require(p.keys().asSequence().toSet()==setOf("slot","id","name","x","y","w","h"))
                LayoutPoint(p.getString("slot"),p.getString("id"),p.getString("name"),p.getDouble("x"),p.getDouble("y"),p.getDouble("w"),p.getDouble("h"))
            })
        }
    }
}
internal data class LayoutFit(val ox:Double,val oy:Double,val scale:Double,val anchors:Int,val residual:Double) {
    fun x(p:LayoutPoint)=ox+p.x*scale
    fun y(p:LayoutPoint)=oy+p.y*scale
}
internal object StandardFarmLayout {
    private fun cx(m:ScanMatch)=m.box.x+m.box.w*.5
    private fun cy(m:ScanMatch)=m.box.y+m.box.h*.5
    private fun size(m:ScanMatch,p:LayoutPoint)=(m.box.w/p.w+m.box.h/p.h)/2
    private fun corresponds(m:ScanMatch,p:LayoutPoint)=if(p.field) m.label.category=="crop" && m.box.hint in setOf(ScanHint.FIELD,ScanHint.LAYOUT) else p.id==m.label.id
    fun fit(template:FarmLayoutTemplate,matches:List<ScanMatch>,width:Int,height:Int):LayoutFit? {
        val candidates=matches.filter { it.score>=.90 && it.box.fits(width,height) &&
            it.box.x>0 && it.box.y>0 && it.box.right<width && it.box.bottom<height }
            .take(24)
        if(candidates.none { m -> template.points.any { !it.field && corresponds(m,it) } })return null
        val pairs=candidates.flatMap { m -> template.points.filter { corresponds(m,it) }.map { m to it } }
            .sortedBy { pair -> template.points.count { it.id==pair.second.id } }.take(72)
        if(pairs.isEmpty())return null
        val found=mutableListOf<LayoutFit>()
        val evaluated=HashSet<String>()
        fun evaluate(ox:Double,oy:Double,s:Double) {
            if(!s.isFinite() || s<minOf(width,height)*.05 || s>minOf(width,height)*.9)return
            val key="${(ox/8).roundToInt()}:${(oy/8).roundToInt()}:${(s/4).roundToInt()}"
            if(evaluated.size>=128 || !evaluated.add(key))return
            val used=mutableSetOf<String>();var total=0.0
            for(m in candidates.sortedByDescending { it.score }) {
                val p=template.points.filter { corresponds(m,it) && it.slot !in used }
                    .minByOrNull { hypot(cx(m)-ox-it.x*s,cy(m)-oy-it.y*s) }?:continue
                val error=hypot(cx(m)-ox-p.x*s,cy(m)-oy-p.y*s)/s
                if(error<=.34 && size(m,p)/s in .55..1.75){used+=p.slot;total+=error}
            }
            if(used.isNotEmpty())found+=LayoutFit(ox,oy,s,used.size,total/used.size)
        }
        // Unique anchor: use known object size only as an approximate scale.
        for((m,p) in pairs)if(template.points.count { it.id==p.id }==1) {
            val s=size(m,p);evaluate(cx(m)-p.x*s,cy(m)-p.y*s,s)
        }
        // Multiple observed instances remove left/middle/right ambiguity.
        for(i in pairs.indices)for(j in i+1 until pairs.size) {
            val (m,p)=pairs[i];val(n,q)=pairs[j]
            if(m===n || p.slot==q.slot)continue
            val rx=q.x-p.x;val ry=q.y-p.y;val d=rx*rx+ry*ry
            if(d<.20)continue
            val s=((cx(n)-cx(m))*rx+(cy(n)-cy(m))*ry)/d
            if(s<=0 || abs(size(m,p)/s-1)>.75 || abs(size(n,q)/s-1)>.75)continue
            evaluate(cx(m)-p.x*s,cy(m)-p.y*s,s)
        }
        val ranked=found.sortedWith(compareByDescending<LayoutFit>{it.anchors}.thenBy{it.residual})
        val best=ranked.firstOrNull()?:return null
        // Do not guess which identical pen is the first when two solutions fit equally.
        if(ranked.any { it.anchors==best.anchors && abs(it.residual-best.residual)<.10 &&
                hypot(it.ox-best.ox,it.oy-best.oy)>best.scale*.45 })return null
        if(best.anchors==1 && candidates.count { m -> template.points.any { it.id==m.label.id } }>1)return null
        return best
    }
    fun proposals(template:FarmLayoutTemplate,matches:List<ScanMatch>,width:Int,height:Int):List<ScanBox> {
        val fit=fit(template,matches,width,height)?:return emptyList()
        return template.points.sortedByDescending{it.field}.mapNotNull { p ->
            val w=(p.w*fit.scale).roundToInt();val h=(p.h*fit.scale).roundToInt()
            val x=(fit.x(p)-w/2.0).roundToInt();val y=(fit.y(p)-h/2.0).roundToInt()
            val l=x.coerceAtLeast(0);val t=y.coerceAtLeast(0);val r=(x+w).coerceAtMost(width);val b=(y+h).coerceAtMost(height)
            val box=ScanBox(l,t,r-l,b-t,ScanHint.LAYOUT,if(p.field)"crop.*" else p.id,
                strongLayout=fit.anchors>=2 && fit.residual<=.22)
            box.takeIf { it.fits(width,height) && it.w.toLong()*it.h>=w.toLong()*h*.55 &&
                matches.none { m -> (m.label.id==p.id || p.field && m.label.category=="crop") && m.box.sameObject(it) } }
        }
    }
}
