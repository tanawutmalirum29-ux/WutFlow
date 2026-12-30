package com.wutflow.app

/** Verify a change in the already measured, initially empty bed. This is
 * occupancy evidence, not an OCR reader or seedling species classifier.
 * The selected seed was independently verified before the drag. */
internal object SowResultEvidence {
    private data class Tile(val plant:Double,val earth:Double,val mixedRows:Int,
                            val distinctPlant:Double,val distinctRows:Int)
    /** Native blue growth bar: used only as an occlusion mask; never as proof
     * of planting, a count, a timer reading, or permission to tap the UI. */
    fun growthPanel(f:HarvestFrame):ScanBox? {
        fun blue(c:Int):Boolean {
            val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
            return b>r+45 && b>g+15 && g>=45
        }
        fun white(c:Int):Boolean {
            val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
            return minOf(r,g,b)>=205 && maxOf(r,g,b)-minOf(r,g,b)<45
        }
        var best:ScanBox?=null
        for(y in (f.h*.62).toInt() until (f.h*.88).toInt() step 2){
            var start=-1
            for(x in (f.w*.18).toInt()..(f.w*.82).toInt()){
                if(blue(f.rgb[y*f.w+x])){if(start<0)start=x}
                else if(start>=0){
                    val length=x-start;val side=(f.h*.021).toInt().coerceAtLeast(4)
                    if(length>=f.w*.18 && length<=f.w*.48 && y-side>=0 &&
                        y+side<f.h && listOf(-side,side).any{dy->
                            (1..5).count{k->white(f.rgb[(y+dy)*f.w+start+length*k/6])}>=3
                        } && (1..5).count{k->
                            blue(f.rgb[(y+2).coerceAtMost(f.h-1)*f.w+start+length*k/6])
                        }>=4) {
                        val l=(start-f.w*.025).toInt().coerceAtLeast(0)
                        val t=(y-f.h*.063).toInt().coerceAtLeast(0)
                        val r=(x+f.w*.21).toInt().coerceAtMost(f.w)
                        val b=(y+f.h*.069).toInt().coerceAtMost(f.h)
                        val candidate=ScanBox(l,t,r-l,b-t)
                        if(best==null || candidate.w>best.w)best=candidate
                    }
                    start=-1
                }
            }
        }
        return best
    }
    private fun read(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int,blocked:List<ScanBox>):Tile? {
        var n=0;var plants=0;var earth=0;var mixed=0;var total=0;var distinctPlants=0;var distinctRows=0
        for(row in -4..4){
            var gr=0;var br=0;var distinct=0
            for(col in -12..12){
                if(kotlin.math.abs(col)+kotlin.math.abs(row)*2>12)continue
                val x=p.x+col*w/36;val y=p.y+row*h/16
                if(x !in 0 until f.w || y !in 0 until f.h)return null
                total++
                if(blocked.any{x in it.x until it.right && y in it.y until it.bottom})continue
                val c=f.rgb[y*f.w+x];val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
                n++
                // Young corn is yellow/olive rather than the bright green
                // wheat seedling. Bare orange furrows must stay separate.
                val leaf=g>=r+6 && g>=b+12 && g>=95 ||
                    r>=105 && g>=82 && r-g in -35..58 && g-b>=40 && b<=120
                val soil=r in 97..237 && g in 33..144 && r-g in 42..142 && g-b in 14..91
                if(leaf){plants++;gr++}
                if(soil){earth++;br++}
                // A brown/olive pixel can pass both broad color ranges.
                // For the new occupancy proof it must not vote twice.
                if(leaf && !soil){distinctPlants++;distinct++}
            }
            if(gr>=2 && br>=2)mixed++
            if(distinct>=2 && br>=2)distinctRows++
        }
        if(n<64 || n<total*.65)return null
        return Tile(plants.toDouble()/n,earth.toDouble()/n,mixed,distinctPlants.toDouble()/n,distinctRows)
    }
    data class Cells(val planted:Set<Int>,val bare:Set<Int>,val total:Int) {
        val complete get()=(planted+bare).size==total
        val confidence get()=(planted.size+bare.size).toDouble()/total
        val full get()=planted.size==total
    }
    /** A selected outline is not planting proof. Mask the entire outlined
     * diamond when its appearance is uncertain; do not count merely green
     * grass or a growth timer as a crop. */
    fun cells(before:WheatBedLock?,now:HarvestFrame,field:VisibleWheatField,
              mask:ScanBox?,panel:ScanBox?):Cells {
        val changes=before?.let{changed(it,now,field,mask,panel)}?:emptySet()
        val bare=mutableSetOf<Int>();val planted=mutableSetOf<Int>()
        val blocked=listOfNotNull(mask,panel)
        for(i in field.points.indices){
            val p=field.points[i];val w=field.tileW;val h=field.tileH
            val box=ScanBox(p.x-w/2,p.y-h/2,w,h)
            if(!VisibleWheatVision.inside(now,p,w,h,mask) || panel?.overlaps(box)==true)continue
            if(i in changes){planted+=i;continue}
            // Fresh golden/olive seedlings (especially corn and soybean)
            // can satisfy the orange-furrow classifier even when the crop
            // is clearly visible. Require repeated interleaved plant and
            // earth samples inside THIS registered diamond, ahead of the
            // bare-soil vote. Uniform lawn, cloud, timer and a single
            // foreground sprite don't provide this mixed texture.
            val tile=read(now,p,w,h,blocked)
            if(tile!=null && tile.distinctPlant in .14.. .62 && tile.earth>=.28 && tile.distinctRows>=6){
                planted+=i;continue
            }
            if(PlantVision.isSoil(now,p,w,h)){bare+=i;continue}
            if(WheatSurvey.shoots(now,p,w,h) ||
                before==null && (WheatSurvey.occupied(now,p,w,h) || PlantingVision.foliage(now,p,w,h)))planted+=i
        }
        return Cells(planted,bare,field.tileCount)
    }
    fun selectedObstruction(f:HarvestFrame,field:VisibleWheatField,mask:ScanBox?,cells:Cells):ScanBox? {
        val unknown=field.points.indices.filter{it !in cells.planted && it !in cells.bare}
        for(i in unknown){
            val p=field.points[i];val w=field.tileW;val h=field.tileH
            if(VisibleWheatVision.inside(f,p,w+8,h+8,mask) && SeedMenuPager.compressedOutline(f,p,w,h))
                return ScanBox(p.x-w/2,p.y-h/2,w,h)
        }
        return null
    }
    /** Strict two independent observations of every cell in a short window. No stale vote
     * survives a camera change or a new drag. */
    class Consensus {
        private val recent=ArrayDeque<Cells>()
        private var field:VisibleWheatField?=null
        fun clear(){recent.clear();field=null}
        fun observe(current:Cells,f:VisibleWheatField):Cells? {
            if(field?.stable(f)!=true)clear()
            field=f
            val prior=recent.lastOrNull()
            recent.addLast(current)
            if(recent.size>3)recent.removeFirst()
            if(prior==null)return null
            // A deer or passing cloud can hide DIFFERENT cells in adjacent
            // views. Require two positive views per tile in the same locked
            // geometry, at most three fresh frames, and no bare contradiction.
            // Empty cells remain consecutive/current-only for a top-up route.
            val planted=(0 until current.total).filterTo(mutableSetOf()){i->
                recent.count{i in it.planted}>=2 && recent.none{i in it.bare}
            }
            return Cells(planted,prior.bare intersect current.bare,current.total)
        }
    }

    fun changed(before:WheatBedLock,now:HarvestFrame,field:VisibleWheatField,
                mask:ScanBox?,panel:ScanBox?):Set<Int> {
        if(!before.field.sameFootprint(field))return emptySet()
        val old=before.field
        val blocking=listOfNotNull(mask,panel)
        return field.points.indices.filterTo(mutableSetOf()){i->
            val prior=read(before.frame,old.points[i],old.tileW,old.tileH,emptyList())?:return@filterTo false
            val fresh=read(now,field.points[i],field.tileW,field.tileH,blocking)?:return@filterTo false
            // Actual positive change on an initially bare measured tile.
            prior.earth>=.65 && prior.plant<=.18 &&
                fresh.plant>=.16 && fresh.plant-prior.plant>=.12 &&
                fresh.earth>=.12 && fresh.mixedRows>=5
        }
    }
}
