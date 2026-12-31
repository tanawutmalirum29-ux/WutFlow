package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import com.wutflow.app.block.model.WbModelFormat
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Fail-closed scene allowlist calibrated from verified actual gameplay.
 * The detached signed field certificate binds its exact digest. Fingerprints
 * cover static UI and safe path surroundings, never OCR/score or board and
 * changing tray contents. A pixel discrepancy blocks input; new themes
 * require a new signed field profile, not a new APK. No profile is bundled by
 * default, so geometry-only recognition can collect shapes but cannot act.
 */
internal class WbSceneGuard private constructor(
    val digest:String,private val width:Int,private val height:Int,
    private val regions:List<Pair<WbRect,String>>
){
    fun matches(w:Int,h:Int,gray:IntArray,board:WbRect,tray:WbRect):Boolean{
        if(w!=width || h!=height || gray.size!=w*h || gray.any{it !in 0..255})return false
        return regions.all{(r,expected)->
            !r.overlaps(board) && !r.overlaps(tray) && regionDigest(w,h,gray,r)==expected
        }
    }
    companion object{
        fun parse(bytes:ByteArray,expectedDigest:String):WbSceneGuard?=runCatching{
            require(bytes.size in 1..16_384 && WbModelFormat.sha256(bytes)==expectedDigest)
            with(WbModelFormat){
                val o=objectOf(bytes)
                require(fields(o)==setOf("schema","kind","width","height","regions") &&
                    integer(o,"schema")==1 && string(o,"kind")=="wb_scene_guard")
                val w=integer(o,"width");val h=integer(o,"height");require(w in 160..768 && h in 160..768)
                val array=o.getJSONArray("regions");require(array.length() in 2..12)
                val regions=(0 until array.length()).map{i->
                    val r=array.getJSONObject(i);require(fields(r)==setOf("left","top","right","bottom","sha256"))
                    val box=WbRect(r.getDouble("left"),r.getDouble("top"),r.getDouble("right"),r.getDouble("bottom"))
                    require(box.valid && box.width*w>=12 && box.height*h>=12)
                    box to digest(r,"sha256")
                }
                require(regions.indices.none{i->regions.drop(i+1).any{regions[i].first.overlaps(it.first)}} &&
                    regions.sumOf{it.first.width*it.first.height}>=.08)
                WbSceneGuard(expectedDigest,w,h,regions)
            }
        }.getOrNull()
        private fun regionDigest(w:Int,h:Int,p:IntArray,r:WbRect):String{
            val x0=ceil(r.left*w).toInt();val x1=floor(r.right*w).toInt()
            val y0=ceil(r.top*h).toInt();val y1=floor(r.bottom*h).toInt()
            val b=ByteArray((x1-x0)*(y1-y0));var i=0
            for(y in y0 until y1)for(x in x0 until x1)b[i++]=p[y*w+x].toByte()
            return WbModelFormat.sha256(b)
        }
    }
}
