package com.wutflow.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Observation and eligibility are separate. A partially growing bed is useful for
 * localization and feedback, but cannot open a tool or supply a drag route. */
internal enum class WheatTile(val th:String,val en:String) {
    EMPTY("ว่าง","empty"), SHOOT("ปลูกแล้ว","planted"), GREEN("ปลูกแล้ว","planted"),
    RIPE("สุก","ripe"), UNKNOWN("ไม่ชัด","unclear")
}

internal data class WheatObservation(
    val field:VisibleWheatField, val tiles:List<WheatTile>, val choice:WheatBedChoice? = null
) {
    val box = field.bounds()
    fun summary(thai:Boolean) = tiles.map{if(it==WheatTile.SHOOT)WheatTile.GREEN else it}
        .groupingBy{it}.eachCount().entries.sortedBy{it.key.ordinal}
        .joinToString(" · "){(tile,n)->(if(thai)tile.th else tile.en)+" "+n}
}

internal object WheatSurvey {
    // Wheat blades are yellow-green with alternating dark stems and bright tips.
    // Grass alone, even on the correct map coordinates, is not a crop.
    private fun blade(c:Int):Boolean {
        val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255
        return g in 96..223 && r-g in -39..18 && g-b>=65 && r-b>=48
    }

    private fun green(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean {
        var hits=0; var n=0; var textured=0
        for(row in -3..3){
            var lo=255;var hi=0
            for(col in -9..9){
                if(abs(col)+abs(row)*2>9)continue
                val x=p.x+col*w/32;val y=p.y+row*h/16-h/8
                if(x !in 0 until f.w || y !in 0 until f.h)return false
                val c=f.rgb[y*f.w+x];val r=c shr 16 and 255
                if(blade(c))hits++
                lo=minOf(lo,r);hi=maxOf(hi,r);n++
            }
            if(hi-lo>=36)textured++
        }
        return hits*100>=n*37 && textured>=5
    }

    // The heads on the next row can cover the lower half of a tile. Sample
    // its upper interior separately, still requiring the same positive texture.
    private fun upper(p:OverlayPoint,h:Int)=OverlayPoint(p.x,p.y-(h*.24).roundToInt())
    fun shoots(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int) =
        PlantVision.isSprouting(f,p,w,h) || PlantVision.isSprouting(f,upper(p,h),w/2,h/2)

    fun upperSoil(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean {
        if(PlantVision.isSoil(f,upper(p,h),w*2/3,h/2))return true
        // Occlusion from a ripe neighbour is diagonal. Test the opposite
        // shoulder of the same diamond, without crossing a tile boundary.
        for(sign in listOf(-1,1)){
            val x=p.x+sign*w*12/100
            for(dy in listOf(20,24)){
                if(PlantVision.isSoil(f,OverlayPoint(x,p.y-h*dy/100),w*3/5,h*2/5))return true
            }
        }
        return PlantVision.isSoil(f,OverlayPoint(p.x,p.y-h*28/100),w*3/5,h*2/5)
    }

    fun occupied(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int):Boolean =
        shoots(f,p,w,h) || green(f,p,w,h) || VisibleRipeWheatVision.ripeTile(f,p,w,h)

    private fun tile(f:HarvestFrame,p:OverlayPoint,w:Int,h:Int,reviewOnly:Boolean):WheatTile = when {
        VisibleRipeWheatVision.ripeTile(f,p,w,h) -> WheatTile.RIPE
        shoots(f,p,w,h) -> WheatTile.SHOOT
        PlantVision.isSoil(f,p,w,h) || upperSoil(f,p,w,h) -> WheatTile.EMPTY
        green(f,p,w,h) -> WheatTile.GREEN
        // Adjacent tall green blades can cover the lower edge of a single
        // ripe corner. A smaller canopy sample may label it, never authorize it.
        reviewOnly && VisibleRipeWheatVision.ripeTile(f,OverlayPoint(p.x,p.y-h/10),w*2/3,h*2/3) -> WheatTile.RIPE
        else -> WheatTile.UNKNOWN
    }

    private fun observe(f:HarvestFrame,field:VisibleWheatField,sowing:Boolean?):WheatObservation? {
        val tiles=field.points.map{tile(f,it,field.tileW,field.tileH,reviewOnly=sowing==null)}
        val choice=when {
            sowing==true && tiles.all{it==WheatTile.EMPTY} -> WheatBedChoice(field,true)
            sowing==false && WheatTile.RIPE in tiles && tiles.all{it==WheatTile.EMPTY || it==WheatTile.RIPE} ->
                WheatBedChoice(field,false)
            // Only positive bare furrows authorize planting. A neighbouring
            // seedling need not be classified by crop or growth stage.
            VisibleWheatVision.vacancies(f,field,null).isNotEmpty() ->
                WheatBedChoice(field,true,local=true)
            else -> null
        }
        if(choice==null && (tiles.count{it==WheatTile.UNKNOWN}>field.tileCount/4 ||
                tiles.none{it==WheatTile.SHOOT || it==WheatTile.GREEN || it==WheatTile.RIPE}))return null
        return WheatObservation(field,tiles,choice)
    }

    /** A local outline is never itself an action. Apply the same full-soil
     * or strict ripe/soil checks as the whole-frame detectors. */
    fun local(f:HarvestFrame,mask:ScanBox?,region:ScanBox,shape:WheatFieldShape=WheatFieldShape.RECTANGLE):WheatObservation? {
        val field=MappedWheatVision.locate(f,mask,region,shape) ?: return null
        return verifyLocal(f,mask,field)
    }

    fun verifyLocal(f:HarvestFrame,mask:ScanBox?,field:VisibleWheatField):WheatObservation? {
        val sowing=when {
            VisibleWheatVision.empty(f,field,mask)==field.tileCount -> true
            VisibleRipeWheatVision.accepts(f,field,allowPartial=true) -> false
            else -> null
        }
        val bed=observe(f,field,sowing) ?: return null
        return bed.copy(choice=bed.choice?.copy(local=true))
    }

    fun read(f:HarvestFrame,mask:ScanBox?):List<WheatObservation> {
        val beds=mutableListOf<WheatObservation>()
        fun add(field:VisibleWheatField,sowing:Boolean?){
            val box=field.bounds()
            if(beds.any{it.box.sameObject(box) && it.box.w>=box.w*.85})return
            val observation=observe(f,field,sowing) ?: return
            // A 2×3 yellow patch can also fit a smaller 3×4 canopy. Retain the
            // complete bed, never a second action on a subset of its tiles.
            beds.removeAll{it.box.sameObject(box)}
            beds+=observation
        }
        VisibleWheatVision.fields(f,mask).forEach{add(it,true)}
        VisibleRipeWheatVision.fields(f,mask,allowPartial=true).forEach{add(it,false)}
        // Only this read-only pass can join sprouts and green plants to soil/gold.
        val mixed=VisibleWheatVision.components(f,mask){VisibleWheatVision.earth(it)||HarvestVision.wheat(it)||blade(it)}
        VisibleRipeWheatVision.footprints(f,mask,mixed,false).forEach{add(it,null)}
        return beds
    }

    /** Manual crops can omit the corners of a bed. Look for spatially separate
     * regions, including one small ripe corner. Never label the entire crop empty. */
    fun mixedCrop(f:HarvestFrame):Boolean {
        if(f.w<84 || f.h<42 || f.w.toDouble()/f.h !in 1.1..2.9)return false
        val w=(f.w/4.0).roundToInt();val h=w/2
        val regions=mutableListOf<Pair<OverlayPoint,WheatTile>>()
        // Include the first and last fully visible sample. Skipping an
        // incomplete outer column can miss a single ripe corner.
        val mx=w/2+1;val my=h/2+1
        for(j in 0..10)for(i in 0..12){
            val p=OverlayPoint(mx+i*(f.w-2*mx-1)/12,my+j*(f.h-2*my-1)/10)
            val t=tile(f,p,w,h,reviewOnly=true)
            if(t!=WheatTile.UNKNOWN)regions+=p to t
        }
        if(regions.size<9)return false
        val gold=regions.filter{it.second==WheatTile.RIPE}
        val rest=regions.filter{it.second!=WheatTile.RIPE}
        return gold.size>=3 && rest.size>=5 && gold.any{(p,_)->
            rest.count{(q,_)->abs(p.x-q.x)+2*abs(p.y-q.y)>w}>=5
        }
    }
}
