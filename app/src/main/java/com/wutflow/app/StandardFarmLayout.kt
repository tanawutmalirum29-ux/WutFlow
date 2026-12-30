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
    val number get()=if(field)slot.removePrefix("field-").toIntOrNull() else null
    // The established signed schema-1 layout has a single documented irregular
    // footprint: user-confirmed field-07. No schema/channel change is needed.
    val wheatShape get()=if(field && slot=="field-07" && w/h in 1.50..2.90)WheatFieldShape.L4 else WheatFieldShape.RECTANGLE
    fun acceptsShape(shape:WheatFieldShape)=if(wheatShape.tileCount==4)shape.tileCount==4 else shape==wheatShape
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
        val starter=FarmLayoutTemplate("1.6.0",listOf(
            LayoutPoint("coop-1","animal.chicken","เล้าไก่ 1",0.0,0.0,1.48,1.27),
            LayoutPoint("coop-2","animal.chicken","เล้าไก่ 2",.89,.47,1.48,1.27),
            LayoutPoint("coop-3","animal.chicken","เล้าไก่ 3",1.78,.94,1.48,1.27),
            LayoutPoint("bakery",BakeryEvidence.ID,Place.BAKERY.th,2.15,-.18,1.27,1.10),
            LayoutPoint("silo","building.silo","ยุ้งฉาง",3.76,-1.02,.70,1.40),
            LayoutPoint("sugar-mill","machine.sugar_mill","เครื่องคั้นอ้อย",0.37,1.45,0.73,0.9),
            LayoutPoint("popcorn-pot","machine.popcorn_pot","เตาป๊อปคอน",3.05,2.7,1.13,0.93),
            LayoutPoint("dairy","machine.dairy","โรงผลิตนม",3.62,1.56,2.02,1.55),
            LayoutPoint("field-01","plot.field","แปลง 1",-0.94,0.85,1.99,1.01),
            LayoutPoint("field-02","plot.field","แปลง 2",-2.07,1.42,1.96,0.98),
            LayoutPoint("field-03","plot.field","แปลง 3",-0.67,2.14,1.97,1.0),
            LayoutPoint("field-04","plot.field","แปลง 4",1.89,2.28,1.96,0.99),
            LayoutPoint("field-05","plot.field","แปลง 5",0.76,2.84,1.97,1.0),
            LayoutPoint("field-06","plot.field","แปลง 6",2.18,3.57,1.97,0.99),
            LayoutPoint("field-07","plot.field","แปลง 7",4.45,3.49,1.4,0.56),
            LayoutPoint("field-08","plot.field","แปลง 8",3.59,4.27,1.98,0.99)
        ))
        fun decode(bytes:ByteArray):FarmLayoutTemplate {
            val root=JSONObject(bytes.decodeToString())
            require(root.keys().asSequence().toSet()==setOf("schema","version","points") && root.getInt("schema")==1)
            val points=root.getJSONArray("points");require(points.length() in 2..80)
            return FarmLayoutTemplate(root.getString("version"),List(points.length()) { i ->
                val p=points.getJSONObject(i)
                require(p.keys().asSequence().toSet()==setOf("slot","id","name","x","y","w","h"))
                val id=p.getString("id")
                val name=p.getString("name")
                LayoutPoint(p.getString("slot"),id,when(id){BakeryEvidence.ID->Place.BAKERY.th;"building.silo"->Place.SILO.th;else->name},
                    p.getDouble("x"),p.getDouble("y"),p.getDouble("w"),p.getDouble("h"))
            })
        }
    }
}
internal data class LayoutFit(val ox:Double,val oy:Double,val scale:Double,val anchors:Int,val residual:Double,
                             val stable:Boolean=false) {
    fun x(p:LayoutPoint)=ox+p.x*scale
    fun y(p:LayoutPoint)=oy+p.y*scale
    fun moved(dx:Int,dy:Int)=copy(ox=ox+dx,oy=oy+dy)
}
internal object StandardFarmLayout {
    private fun cx(m:ScanMatch)=m.box.x+m.box.w*.5
    private fun cy(m:ScanMatch)=m.box.y+m.box.h*.5
    private fun size(m:ScanMatch,p:LayoutPoint)=(m.box.w/p.w+m.box.h/p.h)/2
    private fun corresponds(m:ScanMatch,p:LayoutPoint)=if(p.field) m.label.category=="crop" else p.id==m.label.id
    private fun sizeOk(m:ScanMatch,p:LayoutPoint,s:Double):Boolean {
        val wr=m.box.w/(p.w*s);val hr=m.box.h/(p.h*s)
        val bounds=if(p.field) .63..1.50 else .52..1.75
        return wr in bounds && hr in bounds
    }
    private val fixedMachines=setOf("machine.bakery","machine.sugar_mill","machine.popcorn_pot","machine.dairy","building.silo","machine.salad_bar",OrderBoardEvidence.ID,"building.farmhouse","building.barn","machine.sushi_bar","building.shop")
    /**
     * A fixed object at a clearly impossible relative angle/distance/scale
     * cannot become a second anchor. Use only a stronger, fully visible,
     * unique current observation, and reject only when every plausible zoom
     * from that observation disagrees. One anchor still never proves a slot.
     */
    fun rejectContradictions(template:FarmLayoutTemplate,matches:List<ScanMatch>,width:Int,height:Int):List<ScanMatch>{
        fun point(m:ScanMatch)=template.points.singleOrNull{it.id==m.label.id && m.label.id in fixedMachines}
        val trusted=matches.filter{m->
            val p=point(m)
            p!=null && m.score>=.90 && m.box.x>=2 && m.box.y>=2 &&
                m.box.right<=width-2 && m.box.bottom<=height-2 &&
                (m.box.w.toDouble()/m.box.h)/(p.w/p.h) in .65..1.55
        }
        return matches.filter{m->
            val p=point(m)?:return@filter true
            if(m.score>=.92 || m.box.x<=2 || m.box.y<=2 || m.box.right>=width-2 || m.box.bottom>=height-2)return@filter true
            val independent=trusted.filter{a->a.label.id!=m.label.id && a.score>=m.score+.025}
            if(independent.isEmpty())return@filter true
            fun plausible(a:ScanMatch):Boolean {
                val q=point(a)!!
                val estimate=size(a,q)
                return (0..14).any{i->
                    val s=estimate*(.65+.05*i)
                    s>=10 && hypot(cx(m)-cx(a)-(p.x-q.x)*s,cy(m)-cy(a)-(p.y-q.y)*s)<=s*.85 &&
                        m.box.w/(p.w*s) in .36..2.1 && m.box.h/(p.h*s) in .36..2.1
                }
            }
            independent.any(::plausible)
        }
    }
    private data class Pairing(val m:Int,val p:Int)
    private data class Edge(val m:Int,val p:Int,val residual:Double,val cost:Double)
    private data class CandidateFit(val fit:LayoutFit,val cost:Double,val nonFields:Int,val uniqueFixed:Int,val assignment:Map<Int,Int>)
    /** Visually observed groups jointly identify a layout. A lone identical bed cannot. */
    fun fit(template:FarmLayoutTemplate,matches:List<ScanMatch>,width:Int,height:Int,prior:LayoutFit?=null):LayoutFit? {
        val exactPens=matches.filter{it.box.hint in setOf(ScanHint.COW,ScanHint.COOP)}
        val candidates=matches.filter { m ->
            !(m.box.hint in setOf(ScanHint.NONE,ScanHint.OBJECT) && exactPens.any{a->a.label.id==m.label.id && a.box.overlaps(m.box)}) &&
            m.score>=.85 && m.box.fits(width,height) &&
            m.box.x>=2 && m.box.y>=2 && m.box.right<=width-2 && m.box.bottom<=height-2 }.sortedByDescending{it.box.hint in setOf(ScanHint.COW,ScanHint.COOP)}.take(24)
        val points=template.points
        val pairs=candidates.indices.flatMap { i -> points.indices.filter { corresponds(candidates[i],points[it]) }.map { Pairing(i,it) } }
            .sortedBy { pair -> points.count { it.id==points[pair.p].id } }.take(192)
        if(pairs.isEmpty())return null
        val found=mutableListOf<CandidateFit>()
        val evaluated=HashSet<Triple<Int,Int,Int>>()
        fun evaluate(ox:Double,oy:Double,s:Double,continuity:Boolean=false):CandidateFit? {
            if(!s.isFinite() || s<minOf(width,height)*.05 || s>minOf(width,height)*.9)return null
            val key=Triple((ox/6).roundToInt(),(oy/6).roundToInt(),(s/3).roundToInt())
            if(!continuity && (evaluated.size>=900 || !evaluated.add(key)))return null
            val edges=ArrayList<Edge>()
            for(pair in pairs) {
                val m=candidates[pair.m];val p=points[pair.p]
                val d=hypot(cx(m)-ox-p.x*s,cy(m)-oy-p.y*s)/s
                if(d<=.32 && sizeOk(m,p,s)) {
                    val sizeError=(abs(m.box.w/p.w/s-1)+abs(m.box.h/p.h/s-1))/2
                    edges+=Edge(pair.m,pair.p,d,d+.06*sizeError)
                }
            }
            val usedM=HashSet<Int>();val usedP=HashSet<Int>();val assignment=mutableMapOf<Int,Int>();var residual=0.0;var cost=0.0;var nonFields=0;var uniqueFixed=0
            for(e in edges.sortedBy{it.cost})if(e.m !in usedM && e.p !in usedP) {
                usedM+=e.m;usedP+=e.p;assignment[e.m]=e.p;residual+=e.residual;cost+=e.cost
                if(!points[e.p].field){nonFields++;if(points.count{it.id==points[e.p].id}==1)uniqueFixed++}
            }
            val n=usedM.size
            if(n==0)return null
            return CandidateFit(LayoutFit(ox,oy,s,n,residual/n),cost/n,nonFields,uniqueFixed,assignment).also { if(!continuity)found+=it }
        }
        val carried=prior?.takeIf{it.stable}?.let{evaluate(it.ox,it.oy,it.scale,true)}
        if(carried!=null && carried.fit.residual<=.12 && carried.fit.anchors>=3 &&
            carried.fit.anchors*5>=candidates.size*4) return carried.fit.copy(stable=true)
        for(pair in pairs) {
            val m=candidates[pair.m];val p=points[pair.p]
            if(points.count { it.id==p.id }==1) {
                val s=size(m,p);evaluate(cx(m)-p.x*s,cy(m)-p.y*s,s)
            }
        }
        for(i in pairs.indices)for(j in i+1 until pairs.size) {
            val a=pairs[i];val b=pairs[j]
            if(a.m==b.m || a.p==b.p)continue
            val m=candidates[a.m];val n=candidates[b.m];val p=points[a.p];val q=points[b.p]
            val rx=q.x-p.x;val ry=q.y-p.y;val d=rx*rx+ry*ry
            if(d<.20)continue
            val s=((cx(n)-cx(m))*rx+(cy(n)-cy(m))*ry)/d
            if(s<=0 || !sizeOk(m,p,s) || !sizeOk(n,q,s) ||
                hypot(cx(n)-cx(m)-rx*s,cy(n)-cy(m)-ry*s)>s*.45)continue
            evaluate((cx(m)+cx(n)-(p.x+q.x)*s)/2,(cy(m)+cy(n)-(p.y+q.y)*s)/2,s)
        }
        // Two distinct stationary landmarks constrain scale and direction much
        // more strongly than many interchangeable crop fragments. Only prefer
        // this geometry when both are supported by current visual observations.
        val hasFixedPair=found.any{it.uniqueFixed>=2 && it.fit.residual<.23}
        val ranked=(if(hasFixedPair)found.filter{it.uniqueFixed>=2 && it.fit.residual<.23}else found)
            .sortedWith(compareByDescending<CandidateFit>{if(hasFixedPair)it.uniqueFixed else 0}
                .thenByDescending{it.fit.anchors}.thenBy{it.cost})
        val best=ranked.firstOrNull()
        if(best!=null) {
            val f=best.fit
            val ambiguous=ranked.any { (!hasFixedPair || it.uniqueFixed==best.uniqueFixed) && it.fit.anchors==f.anchors && it.cost<=best.cost+.065 &&
                // Fits with the same observed landmark/field identities
                // are not slot ambiguity just because the distant map origin
                // moves under a small zoom difference. Compare assignments
                // and the actual projected observed locations instead.
                (if(hasFixedPair) {
                    it.assignment!=best.assignment || best.assignment.values.any{j->
                        val p=points[j]
                        hypot(it.fit.x(p)-f.x(p),it.fit.y(p)-f.y(p))>f.scale*.45
                    }
                } else hypot(it.fit.ox-f.ox,it.fit.oy-f.oy)>f.scale*.45) }
            // A uniquely identified, complete permanent machine plus one
            // independently detected, complete field can resolve a two-hit
            // view when their scale, direction and footprint agree tightly.
            // Keep the ambiguity gate: neither a single landmark nor a
            // clipped/weak/layout-predicted crop proves a field identity.
            val observedPair=best.uniqueFixed==1 && best.nonFields==1 && f.anchors==2 &&
                f.residual<=.12 && best.assignment.all { (mi,pi) ->
                    val m=candidates[mi];val p=points[pi]
                    m.score>=.90 && if(p.field) {
                        m.box.hint==ScanHint.FIELD &&
                            m.box.w/(p.w*f.scale) in .80..1.22 &&
                            m.box.h/(p.h*f.scale) in .72..1.30
                    } else {
                        p.id in fixedMachines && m.box.hint!=ScanHint.LAYOUT &&
                            m.box.w/(p.w*f.scale) in .78..1.25 &&
                            m.box.h/(p.h*f.scale) in .75..1.30
                    }
                }
            val strong=!ambiguous && f.residual<.23 &&
                (best.nonFields>=2 || best.nonFields>=1 && f.anchors>=3 || best.nonFields==0 && f.anchors>=4 || observedPair)
            if(strong)return f.copy(stable=true)
            // A clipped, highly distinctive separator still contributes
            // geometry: compare its observed portion with the projection
            // from a fully visible, independently recognized field.
            clippedSeparatorPair(template,matches,width,height)?.let{return it}
            // Only current visual observations can corroborate a carried camera transform.
            if(carried!=null && carried.fit.residual<=.18 && carried.fit.anchors>=maxOf(1,f.anchors-1))
                return carried.fit.copy(stable=true)
            if(!ambiguous && f.anchors==1 && candidates.size==1 && best.nonFields==1)return f
            // A strong single unique landmark may still suggest search areas
            // when unrelated objects are visible. It cannot number plots.
            val unique=candidates.filter{m->points.count{it.id==m.label.id}==1 &&
                m.label.id in fixedMachines && m.score>=.90}.sortedByDescending{it.score}
            val a=unique.firstOrNull()
            if(a!=null && (unique.size==1 || a.score-unique[1].score>=.025)){
                val p=points.single{it.id==a.label.id}
                val s=size(a,p)
                if(s in minOf(width,height)*.05..minOf(width,height)*.9)
                    return LayoutFit(cx(a)-p.x*s,cy(a)-p.y*s,s,1,0.0)
            }
        } else if(carried!=null && carried.fit.residual<=.18) return carried.fit.copy(stable=true)
        return clippedSeparatorPair(template,matches,width,height)
    }
    private fun clippedSeparatorPair(template:FarmLayoutTemplate,matches:List<ScanMatch>,
                                     width:Int,height:Int):LayoutFit? {
        fun full(b:ScanBox)=b.x>=2 && b.y>=2 && b.right<=width-2 && b.bottom<=height-2
        // Only use the two explicitly trained separators, not arbitrary
        // objects or layout-generated matches at the screen boundary.
        val separators=matches.filter { m ->
            m.score>=.94 && m.box.fits(width,height) && !full(m.box) &&
                ((m.label.id=="machine.sugar_mill" && m.box.hint==ScanHint.SUGAR) ||
                 (m.label.id=="machine.popcorn_pot" && m.box.hint==ScanHint.POPCORN)) &&
                template.points.count{it.id==m.label.id}==1
        }
        if(separators.size!=1)return null
        val anchor=separators.single()
        val point=template.points.single{it.id==anchor.label.id}
        // A competing complete fixed landmark must be resolved by the
        // ordinary multi-anchor path instead, never ignored.
        if(matches.any{it!==anchor && it.label.id in fixedMachines && it.score>=.90 && full(it.box)})
            return null
        data class Option(val slot:String,val fit:LayoutFit,val score:Double)
        val options=mutableListOf<Option>()
        for(m in matches.filter{it.label.category=="crop" && it.score>=.90 &&
                               it.box.hint==ScanHint.FIELD && full(it.box)}) {
            for(p in template.points.filter{it.field}) {
                val s=size(m,p)
                if(s<minOf(width,height)*.05 || s>minOf(width,height)*.9)continue
                if(m.box.w/(p.w*s) !in .85..1.15 || m.box.h/(p.h*s) !in .85..1.15)continue
                val fit=LayoutFit(cx(m)-p.x*s,cy(m)-p.y*s,s,2,0.0,true)
                val expected=projected(point,fit,width,height)?:continue
                val fraction=expected.w.toDouble()*expected.h/(point.w*s*point.h*s)
                if(fraction !in .45.. .98 || full(expected))continue
                val overlap=expected.iou(anchor.box)
                if(overlap<.72)continue
                val centerDelta=hypot(cx(anchor)-(expected.x+expected.w*.5),
                    cy(anchor)-(expected.y+expected.h*.5))/s
                if(centerDelta>.14)continue
                options+=Option(p.slot,fit.copy(residual=centerDelta/2),overlap)
            }
        }
        val ranked=options.sortedByDescending{it.score}
        val best=ranked.firstOrNull()?:return null
        if(ranked.drop(1).any{it.score>=best.score-.12 &&
              (abs(it.fit.ox-best.fit.ox)>best.fit.scale*.35 ||
               abs(it.fit.oy-best.fit.oy)>best.fit.scale*.35)})return null
        return best.fit
    }

    private fun projected(p:LayoutPoint,fit:LayoutFit,width:Int,height:Int):ScanBox? {
        val w=(p.w*fit.scale).roundToInt();val h=(p.h*fit.scale).roundToInt()
        val x=(fit.x(p)-w/2.0).roundToInt();val y=(fit.y(p)-h/2.0).roundToInt()
        val l=x.coerceAtLeast(0);val t=y.coerceAtLeast(0);val r=(x+w).coerceAtMost(width);val b=(y+h).coerceAtMost(height)
        return ScanBox(l,t,r-l,b-t,ScanHint.LAYOUT,if(p.field)"crop.*" else p.id,fit.stable && fit.residual<=.23)
            .takeIf{it.fits(width,height) && it.w.toLong()*it.h>=w.toLong()*h*.35}
    }
    /** One slot per visual hit; position cannot create a rectangle on its own. */
    fun assign(template:FarmLayoutTemplate,matches:List<ScanMatch>,width:Int,height:Int,fit:LayoutFit?):List<ScanMatch> {
        if(fit==null || !fit.stable)return rejectContradictions(template,matches,width,height).map{it.copy(layoutPoint=null)}
        val exactPens=matches.filter{it.box.hint in setOf(ScanHint.COW,ScanHint.COOP)}
        val choices=matches.mapIndexed { i,m ->
            if(m.box.hint in setOf(ScanHint.NONE,ScanHint.OBJECT) &&
                exactPens.any{a->a.label.id==m.label.id && a.box.overlaps(m.box)})return@mapIndexed null
            template.points.mapIndexedNotNull { j,p ->
                if(!corresponds(m,p))return@mapIndexedNotNull null
                val expected=projected(p,fit,width,height)?:return@mapIndexedNotNull null
                val d=hypot(cx(m)-expected.x-expected.w*.5,cy(m)-expected.y-expected.h*.5)/fit.scale
                val overlap=m.box.iou(expected)
                // Ripe corn's tall canopy shifts the visual box from its bed.
                // Keep permanent footprint/ID; allow a slightly larger center
                // tolerance only with stable geometry and real overlap.
                val tallCorn=p.field && m.label.id=="crop.corn"
                if(d<=(if(tallCorn).50 else .38) && overlap>=(if(tallCorn).25 else .18))
                    Edge(i,j,d,d+.15*(1-overlap)) else null
            }.sortedBy{it.cost}.let{ list ->
                val first=list.firstOrNull()
                if(first!=null && (list.size==1 || list[1].cost-first.cost>.12))first else null
            }
        }.filterNotNull().sortedBy{it.cost}
        val used=HashSet<Int>();val byMatch=HashMap<Int,LayoutPoint>()
        for(e in choices)if(used.add(e.p))byMatch[e.m]=template.points[e.p]
        // This is a fixed user-confirmed farm. Only suppress a known singleton
        // at a contradictory location when >=2 OTHER current visual anchors
        // independently corroborate the transform. Unmapped/unknown types and
        // uncertain or lone-anchor views retain normal visual recognition.
        val singletonIds=fixedMachines
        return matches.mapIndexedNotNull { i,m ->
            val point=byMatch[i]
            // The fixed layout has exactly three chicken coops and three cow pens.
            // Once all slots of a repeated family have independent assignments,
            // any extra box is a duplicate/false match, not a fourth animal pen.
            val repeated=template.points.filter { it.id==m.label.id }
            if(point==null && repeated.size>1 && m.label.category=="animal" &&
                m.box.hint in setOf(ScanHint.NONE,ScanHint.OBJECT) &&
                matches.any{a->a.label.id==m.label.id && a.box.hint in setOf(ScanHint.COW,ScanHint.COOP) &&
                    a.box.overlaps(m.box)})return@mapIndexedNotNull null
            if(point==null && m.label.category=="animal" && repeated.size>1 && fit.stable &&
                fit.anchors>=repeated.size && fit.residual<=.20 &&
                byMatch.values.count { it.id==m.label.id }==repeated.size) return@mapIndexedNotNull null
            // A crop classifier may see a roof or wooden machine base as soil.
            // With multiple anchors, the observed box must not occupy a known
            // machine/pen location better than any actual plot location.
            if(point==null && m.label.category=="crop" && fit.anchors>=3 && fit.residual<=.20 && byMatch.size>=3){
                val fields=template.points.filter{it.field}.mapNotNull{projected(it,fit,width,height)}
                val other=template.points.filterNot{it.field}.mapNotNull{projected(it,fit,width,height)}
                val fieldOverlap=fields.maxOfOrNull{m.box.iou(it)}?:0.0
                if(other.any{b->m.box.iou(b)>=.35 && m.box.iou(b)>fieldOverlap+.15 &&
                    hypot(cx(m)-b.x-b.w*.5,cy(m)-b.y-b.h*.5)<=fit.scale*.45})
                    return@mapIndexedNotNull null
            }
            val known=if(point==null && m.label.id in singletonIds)
                template.points.singleOrNull { it.id==m.label.id } else null
            val otherAnchors=if(known!=null && fit.residual<=.14 && fit.anchors>=2)
                byMatch.count { (j,p) -> p.id!=m.label.id && matches[j].score>=.85 &&
                    matches[j].box.x>=2 && matches[j].box.y>=2 &&
                    matches[j].box.right<=width-2 && matches[j].box.bottom<=height-2 } else 0
            val precisePenAnchors=byMatch.count{(j,p)->p.id!=m.label.id &&
                matches[j].box.hint in setOf(ScanHint.COW,ScanHint.COOP) && matches[j].score>=.85 &&
                matches[j].box.x>=2 && matches[j].box.y>=2 &&
                matches[j].box.right<=width-2 && matches[j].box.bottom<=height-2}
            if(known!=null && otherAnchors>=2 && (byMatch.values.any{it.id!=m.label.id && !it.field && template.points.count{p->p.id==it.id}==1}
                || otherAnchors>=3 && precisePenAnchors>=3)) {
                val expected=projected(known,fit,width,height)
                // Tolerate clipped objects/loose crops; reject only a clearly
                // different location, never convert it into the expected label.
                val outside=expected==null || (m.box.iou(expected)<.12 &&
                    hypot(cx(m)-expected.x-expected.w*.5,cy(m)-expected.y-expected.h*.5)>fit.scale*.65)
                if(outside)return@mapIndexedNotNull null
            }
            m.copy(layoutPoint=point)
        }
    }
    fun proposals(template:FarmLayoutTemplate,matches:List<ScanMatch>,width:Int,height:Int,
                  fit:LayoutFit?=fit(template,matches,width,height)):List<ScanBox> {
        if(fit==null)return emptyList()
        return template.points.sortedByDescending{it.field}.flatMap { p ->
            val box=projected(p,fit,width,height)?:return@flatMap emptyList()
            if(matches.any { m -> (m.label.id==p.id || p.field && m.label.category=="crop") &&
                (m.layoutPoint?.slot==p.slot || (m.layoutPoint==null && m.box.sameObject(box) &&
                    hypot(cx(m)-box.x-box.w*.5,cy(m)-box.y-box.h*.5)<=fit.scale*.22)) })return@flatMap emptyList()
            // A template-localized oven can sit behind the HUD/cloud. Search
            // its upper visible body as well, without accepting a name from
            // position alone or synthesizing a full object.
            val partial=if(fit.stable && p.id=="machine.bakery" && box.h>=36)
                box.copy(h=(box.h*.72).roundToInt()).takeIf{it.fits(width,height)} else null
            listOfNotNull(box,partial)
        }.distinct()
    }
}
