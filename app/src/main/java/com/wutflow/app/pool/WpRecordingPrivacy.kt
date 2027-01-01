package com.wutflow.app.pool

import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Only recording pixels, not recognition or interactions. A new plan is
 * calculated for each actual encoder input frame; null means all black. */
internal object WpRecordingPrivacy {
    data class Control(val x:Int,val y:Int,val radius:Int,val circle:Boolean)
    data class Mask(val top:Int,val hudEnd:Int,val green:List<Pair<Int,Int>>,val controls:List<Control> = emptyList())

    fun plan(image:Pixels,foreground:Boolean):Mask? {
        if (!foreground) return null
        val b=PoolVision.recordingTable(image) ?: return null
        // The player rows sit above the wooden rail. Cover the complete
        // name/menu/avatar/ball-slot/centre bar, with a small rail overlap.
        // Keep the outer right-hand spin/cue control gutter.
        val top=(b.t-.07*b.h).roundToInt().coerceIn(0,image.h)
        val end=(b.r+.12*b.h).roundToInt().coerceIn(0,image.w)
        if (top<=0 || end<=0 || image.w-end>image.w*.12) return null
        return Mask(top,image.w,ownGreenArc(image,b,top,end),rightControls(image,b,end))
    }

    /** Do not expose an entire right-hand gutter. The two game controls
     * must have their own evidence, and are whitelisted only as tiny shapes
     * beyond the player HUD. Unknown text/avatars stay covered. */
    private fun rightControls(f:Pixels,b:Bounds,hudEnd:Int):List<Control> {
        val radius=max(4,(b.h*.052).roundToInt())
        val results=ArrayList<Control>(2)
        fun colour(x:Int,y:Int)=if(x in 0 until f.w && y in 0 until f.h)f[x,y] else 0
        fun pearl(c:Int):Boolean {
            val r=c shr 16 and 255;val g=c shr 8 and 255;val bl=c and 255
            return minOf(r,g,bl)>130 && maxOf(r,g,bl)-minOf(r,g,bl)<50
        }
        fun red(c:Int)=c shr 16>120 && (c shr 16)-(c shr 8 and 255)>40 && (c shr 16)-(c and 255)>40
        var bestSpin:Control?=null;var bestScore=0
        // Locate the marker only in the expected tiny right-control area,
        // not by reading arbitrary red/white shapes elsewhere in the HUD.
        for(y in radius..minOf(b.t-radius,f.h/8))for(x in hudEnd+radius until f.w-radius){
            if(!red(colour(x,y)))continue
            val ring=(0 until 16).count{k->
                val angle=k*Math.PI/8
                val dx=(kotlin.math.cos(angle)*radius*.68).roundToInt()
                val dy=(kotlin.math.sin(angle)*radius*.68).roundToInt()
                pearl(colour(x+dx,y+dy))
            }
            if(ring>=13 && ring>bestScore){bestScore=ring;bestSpin=Control(x,y,radius,true)}
        }
        bestSpin?.let(results::add)
        // The cue tile usually straddles the end of the top strip. It is
        // retained only when both blue tile and warm cue strokes are visible.
        val x=(f.w+b.r)*.5
        val y=b.t-b.h*.045
        val cx=x.roundToInt();val cy=y.roundToInt()
        if(cx-radius>=hudEnd && cy-radius>=0 && cx+radius<f.w && cy+radius<f.h) {
            var blue=0;var warm=0;var count=0
            for(j in cy-radius..cy+radius)for(i in cx-radius..cx+radius){
                val c=colour(i,j);val r=c shr 16 and 255;val g=c shr 8 and 255;val bl=c and 255
                if(bl>g+16 && g>r+16 && bl>100)blue++
                if(r>bl+40 && g>bl+30 && r>120)warm++
                count++
            }
            if(blue*100>=count*35 && warm*100>=count*8)results+=Control(cx,cy,radius,false)
        }
        return results
    }

    /** Source remains read-only, including padding. No HUD bytes are copied
     * to destination. The same code is used by both actual video encoders. */
    fun copyMaskedRgba(source:ByteBuffer,stride:Int,w:Int,h:Int,sampleW:Int,sampleH:Int,
                       plan:Mask?,dest:ByteBuffer,blackRow:ByteArray) {
        require(w>0 && h>0 && sampleW>0 && sampleH>0 &&
            stride>=w*4 && source.limit()>=(h-1L)*stride+w*4 &&
            blackRow.size==w*4 && dest.capacity()==w*h*4)
        val top=if(plan==null)h else ceil(plan.top.toDouble()*h/sampleH).toInt().coerceIn(0,h)
        val end=if(plan==null)w else ceil(plan.hudEnd.toDouble()*w/sampleW).toInt().coerceIn(0,w)
        val raw=source.duplicate()
        dest.clear()
        for(y in 0 until h) {
            val maskBytes=if(y<top)end*4 else 0
            if(maskBytes>0)dest.put(blackRow,0,maskBytes)
            if(maskBytes<w*4){
                raw.limit(source.limit());raw.position(y*stride+maskBytes);raw.limit(y*stride+w*4)
                dest.put(raw)
            }
        }
        // Tiny independently confirmed control shapes are spared. The
        // entire remaining top gutter was blackened above.
        for(c in plan?.controls.orEmpty()) {
            val x0=(c.x-c.radius)*w/sampleW;val x1=(c.x+c.radius+1)*w/sampleW
            val y0=(c.y-c.radius)*h/sampleH;val y1=(c.y+c.radius+1)*h/sampleH
            for(y in max(0,y0) until minOf(y1,top))for(x in max(0,x0) until minOf(x1,w)) {
                val dx=x.toDouble()*sampleW/w-c.x
                val dy=y.toDouble()*sampleH/h-c.y
                if(c.circle && dx*dx+dy*dy>c.radius*c.radius)continue
                val from=y*stride+x*4;val to=(y*w+x)*4
                for(k in 0..3)dest.put(to+k,source.get(from+k))
            }
        }
        // Paint solely flat green ink for points of the measured arc. No
        // underlying profile/avatar colour is allowed into the texture.
        for((sx,sy) in plan?.green.orEmpty()) {
            val x0=sx*w/sampleW;val y0=sy*h/sampleH
            val x1=max(x0+1,(sx+1)*w/sampleW);val y1=max(y0+1,(sy+1)*h/sampleH)
            for(y in max(0,y0) until minOf(y1,top))for(x in max(0,x0) until minOf(x1,end)){
                val offset=(y*w+x)*4
                dest.put(offset,0x31);dest.put(offset+1,0xe9.toByte());dest.put(offset+2,0x50);dest.put(offset+3,0xff.toByte())
            }
        }
        dest.position(0)
    }

    private fun ownGreenArc(image:Pixels,b:Bounds,top:Int,end:Int):List<Pair<Int,Int>> {
        val scale=b.h/390.0
        val cx=(b.l+b.r)*.5-91*scale // ONLY our left seat
        val cy=b.t-88.5*scale
        val tol=max(1,(3*scale).roundToInt())
        val outside=max(2,(8*scale).roundToInt())
        fun green(x:Int,y:Int):Boolean {
            if (x !in 0 until end || y !in 0 until top) return false
            val c=image[x,y]
            val g=c shr 8 and 255
            return g>=151 && g>(c shr 16)+80 && g>(c and 255)+80
        }
        // Match the independently measured arc, and allow only a tiny
        // translation for downsample/crop quantization. Never reveal avatar
        // pixels: convert supported perimeter positions into a flat green ink.
        val shift=max(1,(4*scale).roundToInt())
        val vertical=max(2,(16*scale).roundToInt()) // mouth-core vs inner-felt origin
        var best=emptyList<Pair<Int,Int>>()
        for (sx in -shift..shift) for (sy in -vertical..vertical) {
            val seen=ArrayList<Pair<Int,Int>>(244)
            var last=0
            for (i in 0 until 244) {
                val edge=(i+30)/61
                val along=(i+30)%61-30
                val dx=when(edge){1 -> -30;2 -> along;3 -> 30;else -> -along}
                val dy=when(edge){1 -> along;2 -> 30;3 -> -along;else -> -30}
                val x=(cx+sx+dx*scale).roundToInt()
                val y=(cy+sy+dy*scale).roundToInt()
                val nx=if(edge%2==1)dx/30 else 0
                val ny=if(edge%2==0)dy/30 else 0
                if(green(x+outside*nx,y+outside*ny))continue
                if((-tol..tol).any{ green(x+it*nx,y+it*ny) }) {
                    seen+=x to y
                    if(i<238)last=i+1
                }
            }
            if(seen.size>=50 && seen.size*10>=last*8 && seen.size>best.size)best=seen
        }
        return best.distinct()
    }
}
