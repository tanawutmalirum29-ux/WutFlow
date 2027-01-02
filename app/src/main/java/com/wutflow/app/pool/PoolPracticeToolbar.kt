package com.wutflow.app.pool

import kotlin.math.roundToInt

/** Practice checks only the requested rack control on a cleared table.
 * The separate manual aim assistant can still identify the whole editor. */
internal object PoolPracticeToolbar {
    // The 15-ball icon points left. Its lower right corner is white
    // where the adjacent 9-ball diamond is blue. Never use a screen
    // coordinate alone to identify this tap.
    fun triangle(image:Pixels,table:Bounds):V? {
        if (table.h<260) return null
        val scale=table.h/390.0
        val centre=V((table.l+table.r)*.5+142*scale,table.t-65*scale)
        if (!rackButton(image,centre,scale)) return null
        fun white(xs:IntRange,ys:IntRange):Int {
            var count=0
            for (j in ys) for (i in xs) {
                val x=(centre.x+i*scale).roundToInt()
                val y=(centre.y+j*scale).roundToInt()
                if (x !in 0 until image.w || y !in 0 until image.h) continue
                val c=image[x,y]
                if (minOf(c shr 16,c shr 8 and 255,c and 255)>190) count++
            }
            return count
        }
        return centre.takeIf { white(-17..-10,-4..4)>=9 && white(9..16,-4..4)>=12 &&
            white(9..16,10..17)>=14 && white(-17..-10,10..17)<=5 }
    }

    private fun rackButton(image:Pixels,centre:V,scale:Double):Boolean {
        var blue=0
        var white=0
        for (dy in -11..17 step 2) for (dx in -28..28 step 2) {
            val x=(centre.x+dx*scale).roundToInt()
            val y=(centre.y+dy*scale).roundToInt()
            if (x !in 0 until image.w || y !in 0 until image.h) return false
            val c=image[x,y]
            val r=c shr 16
            val g=c shr 8 and 255
            val b=c and 255
            if (r<50 && g in 58..132 && b>g+54) blue++
            if (dx in -18..18 && minOf(r,g,b)>195) white++
        }
        return blue in 240..390 && white in 28..165
    }

    /** The practice control outside the cloth remains available when its
     * editor palette is closed. Check the blue tile, dark well and both red
     * rails from the real practice HUD, not just a fixed screen coordinate. */
    fun controlVisible(image:Pixels,table:Bounds):Boolean {
        if (table.h<260) return false
        val scale=table.h/389.0
        fun pixel(dx:Int,dy:Int):Int {
            val x=(table.l+dx*scale).roundToInt()
            val y=(table.t+dy*scale).roundToInt()
            return if (x in 0 until image.w && y in 0 until image.h) image[x,y] else 0
        }
        fun blue(c:Int)=c shr 16<75 && (c and 255)>(c shr 8 and 255)+27 &&
            (c shr 8 and 255)>=65
        fun red(c:Int)=c shr 16>=75 && (c shr 16)>(c shr 8 and 255)+35 &&
            (c shr 16)>(c and 255)+30
        val top=listOf(-100,-94,-88,-82,-76,-70).count { blue(pixel(it,-48)) }
        val dark=pixel(-84,-36)
        return top>=5 && maxOf(dark shr 16,dark shr 8 and 255,dark and 255)<55 &&
            red(pixel(-96,-30)) && red(pixel(-66,-30)) &&
            blue(pixel(-84,-12))
    }

    /** The WP floating status strip can hide the two rightmost editor
     * controls (observed in the live 1.4.11 offline table). The left
     * palette on the same screen is still visible. Require the separate
     * offline practice control and multiple numbered palette disks; the
     * closed editor / ordinary game HUD cannot satisfy this pattern.
     * This is observation only, not permission to tap a palette item. */
    fun editVisibleForRemote(image:Pixels,table:Bounds):Boolean {
        if (visible(image,table)) return true
        if (!controlVisible(image,table) || table.w.toDouble()/table.h !in 1.96..2.04) return false
        val scale=table.h/390.0
        val centre=(table.l+table.r)*.5
        fun pixel(x:Int,y:Int):Int {
            val u=(centre+x*scale).roundToInt(); val v=(table.t+y*scale).roundToInt()
            return if (u in 0 until image.w && v in 0 until image.h) image[u,v] else 0
        }
        fun red(c:Int)=c shr 16>135 && (c shr 8 and 255)<85 && (c and 255)<95
        fun blue(c:Int)=c shr 16<85 && (c shr 8 and 255) in 40..135 && (c and 255)>110
        fun white(c:Int)=minOf(c shr 16,c shr 8 and 255,c and 255)>175
        fun colour(x:Int,test:(Int)->Boolean):Boolean =
            listOf(-14,14).all { dx -> (-5..5).count { dy -> test(pixel(x+dx,-64+dy)) }>=7 }
        fun number(x:Int):Boolean = (-7..7).sumOf { i -> (-6..6).count { j -> white(pixel(x+i,-64+j)) } }>=38
        val solids=colour(-286,::red) && colour(-336,::blue)
        val stripes=colour(-286,::blue) && colour(-235,::red)
        val companion=if(solids)-336 else -235
        // Require both independent number disks, not coloured buttons.
        return (solids||stripes) && number(-286) && number(companion)
    }

    fun visible(image:Pixels,table:Bounds):Boolean {
        if (table.h<260) return false
        // Relative to the centre of the top cushion in a 390-high cloth.
        // The WP status strip may cover the top of the editor buttons.
        val scale=table.h/390.0
        val centre=(table.l+table.r)*.5
        fun pixel(x:Int,y:Int):Int {
            val u=(centre+x*scale).roundToInt()
            val v=(table.t+y*scale).roundToInt()
            return if (u in 0 until image.w && v in 0 until image.h) image[u,v] else 0
        }
        fun rack(x:Int)=rackButton(image,V(centre+x*scale,table.t-65*scale),scale)
        if (!rack(142) || !rack(232)) return false
        // Both edges of the orange clear button and the red/green balls
        // in separate positions of the editor's ball palette.
        for (x in listOf(292,349)) for (y in -72..-52 step 5) {
            val c=pixel(x,y)
            if (c shr 16<180 || (c shr 8 and 255) !in 55..173 || (c and 255)>70) return false
        }
        val red=pixel(-273,-64)
        val green=pixel(-119,-64)
        return red shr 16>150 && (red shr 8 and 255)<75 && (red and 255)<95 &&
            green shr 16<75 && (green shr 8 and 255)>90 && (green and 255)<65
    }
}

/** A single empty detection can be a gap at a pocket. Require a live
 * cue, the resting left control and an unchanged rack button together. */
internal class PoolPracticeRack {
    private var first=0L
    private var last=0L
    private var frames=0
    private var cue=V.ZERO
    private var button=V.ZERO

    fun reset() { frames=0 }

    fun observe(image:Pixels,d:Detection?,at:Long,idle:Boolean,stable:Boolean,moving:Boolean):V? {
        val ball=d?.balls?.singleOrNull()
        val point=if (d!=null && d.positionsOnly && ball?.number==0 && ball.confidence>=.74 &&
            !ball.remembered && !moving && stable && idle && !d.ui.placing && !d.ui.aimOnly &&
            d.ui.prohibited==null && powerBarHint(d.ui,idle)==null && PoolMouths.read(d.pockets)!=null)
            PoolPracticeToolbar.triangle(image,d.table) else null
        if (point==null || ball==null) {
            reset()
            return null
        }
        if (frames==0 || at-last !in 1..500 || (cue-ball.center).length()>.006 ||
            (point-button).length()>2) {
            frames=0
            first=at
            cue=ball.center
            button=point
        }
        last=at
        frames++
        return point.takeIf { frames>=8 && at-first>=1000 }
    }
}
