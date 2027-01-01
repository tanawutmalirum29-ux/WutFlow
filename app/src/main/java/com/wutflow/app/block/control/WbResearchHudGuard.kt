package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import kotlin.math.roundToInt

/** A second, deliberately separate HUD-presence/steadiness guard for research
 * gestures. The exact score RGB hash remains unchanged for evidence and
 * research labels. White digit strokes are compared while ignoring small
 * colored glow/particle changes; this never reads a numeric score.
 */
internal class WbResearchHudGuard private constructor(private val cells:BooleanArray){
    fun compatible(other:WbResearchHudGuard):Boolean{
        val union=cells.indices.count{cells[it]||other.cells[it]}
        val changed=cells.indices.count{cells[it]!=other.cells[it]}
        return union>0&&changed<=maxOf(3,(union*.12).roundToInt())
    }
    companion object{
        fun capture(w:Int,h:Int,rgb:IntArray,score:WbRect):WbResearchHudGuard?{
            if(w<=0||h<=0||rgb.size!=w*h||!score.valid)return null
            // High score and settings sit in the upper/outer HUD. Sample the
            // central lower part containing the large current-score glyphs.
            val x0=((score.left+score.width*.12)*w).roundToInt()
            val x1=((score.right-score.width*.12)*w).roundToInt()
            val y0=((score.top+score.height*.35)*h).roundToInt()
            val y1=(score.bottom*h).roundToInt()
            val gw=32;val gh=16
            if(x1-x0<gw||y1-y0<gh)return null
            val cells=BooleanArray(gw*gh)
            for(gy in 0 until gh)for(gx in 0 until gw){
                val l=x0+(x1-x0)*gx/gw;val r=x0+(x1-x0)*(gx+1)/gw
                val t=y0+(y1-y0)*gy/gh;val b=y0+(y1-y0)*(gy+1)/gh
                var white=0
                for(y in t until b)for(x in l until r){
                    val p=rgb[y*w+x];val red=p shr 16 and 255;val green=p shr 8 and 255;val blue=p and 255
                    val lo=minOf(red,green,blue);val hi=maxOf(red,green,blue)
                    if(lo>=175&&hi-lo<=55)white++
                }
                cells[gy*gw+gx]=white>=maxOf(1,((r-l)*(b-t)*.25).roundToInt())
            }
            val count=cells.count{it}
            val columns=(0 until gw).count{x->(0 until gh).any{y->cells[y*gw+x]}}
            val rows=(0 until gh).count{y->(0 until gw).any{x->cells[y*gw+x]}}
            // Abstain on a blank region or a solid bright popup.
            if(count !in 12..(gw*gh/2)||columns<5||rows<3)return null
            return WbResearchHudGuard(cells)
        }
    }
}

/** Actual board + tray and exact scene/window checks remain mandatory. If
 * white HUD shape is unavailable, fall back to the original exact score hash. */
internal fun WbLiveFrame.researchHudMatches(other:WbLiveFrame):Boolean{
    if(!scoreContext||!other.scoreContext||scoreHash==null||other.scoreHash==null)return false
    if(scoreHash==other.scoreHash)return true
    val a=researchHudGuard?:return false
    val b=other.researchHudGuard?:return false
    return a.compatible(b)
}
