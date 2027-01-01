package com.wutflow.app.block.control

import com.wutflow.app.block.WbRect
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** In-memory grayscale montage of actual board and tray rectangles, not a
 * full screenshot. No score, toolbars, private app pixels or synthetic art.
 * Encode only when an event is selected for evidence, never per frame disk
 * capture. PNG hash binds the exact bounded encoded bytes, independently of
 * the raw grayscale ROI capture digest.
 */
internal class WbEvidenceImage private constructor(private val width:Int,private val height:Int,private val pixels:ByteArray?,private val rgb:IntArray?=null){
    fun png():ByteArray?{
        val colors=rgb
        if(colors!=null)return WbTrayPng.encode(width,height,colors)
        var w=width;var h=height;var p=pixels?:return null
        repeat(6){
            val encoded=encode(w,h,p)
            if(encoded.size<=65_536)return encoded
            val nw=(w*.78).toInt();val nh=(h*.78).toInt()
            if(nw<128 || nh<128)return null
            val next=ByteArray(nw*nh){i->p[(i/nw*h/nh)*w+(i%nw*w/nw)]}
            w=nw;h=nh;p=next
        }
        return null
    }
    /** Left is stable after placement, right is a real earlier animation
     * sample. Only RGB game crops, never fabricated text or score. */
    fun withFeedback(other:WbEvidenceImage):WbEvidenceImage?{
        val a=rgb?:return null;val b=other.rgb?:return null
        val w=width+8+other.width;val h=maxOf(height,other.height)
        if(w>1536||h>1000)return null
        val p=IntArray(w*h){0x0c0c0c}
        for(y in 0 until height)System.arraycopy(a,y*width,p,y*w,width)
        for(y in 0 until other.height)System.arraycopy(b,y*other.width,p,y*w+width+8,other.width)
        return WbEvidenceImage(w,h,null,p)
    }
    companion object{
        fun singleCrop(w:Int,h:Int,p:IntArray,region:WbRect):WbEvidenceImage?=runCatching{
            require(w in 160..768 && h in 160..768 && p.size==w*h && region.valid && region.width*region.height<=.25)
            val x0=ceil(region.left*w).toInt();val x1=floor(region.right*w).toInt()
            val y0=ceil(region.top*h).toInt();val y1=floor(region.bottom*h).toInt()
            val cw=x1-x0;val ch=y1-y0;require(cw>=8 && ch>=8 && cw*ch<=65_536)
            WbEvidenceImage(cw,ch,ByteArray(cw*ch){i->p[(y0+i/cw)*w+x0+i%cw].toByte()})
        }.getOrNull()
        /** Color review montage of only the measured board and tray. Retain
         * real RGB because flat themes may have similar grayscale levels. */
        fun colorCapture(w:Int,h:Int,p:IntArray,board:WbRect,tray:WbRect,score:WbRect?=null):WbEvidenceImage?=runCatching{
            require(w in 160..768 && h in 160..768 && p.size==w*h && board.valid&&tray.valid&&!board.overlaps(tray))
            fun region(r:WbRect)=intArrayOf(ceil(r.left*w).toInt(),ceil(r.top*h).toInt(),floor(r.right*w).toInt(),floor(r.bottom*h).toInt())
            val b=region(board);val t=region(tray);val bw=b[2]-b[0];val bh=b[3]-b[1];val tw=t[2]-t[0];val th=t[3]-t[1]
            require(minOf(bw,bh,tw,th)>=8)
            val sr=score?.takeIf{it.valid&&!it.overlaps(board)&&!it.overlaps(tray)}?.let(::region)
            val sw=sr?.let{it[2]-it[0]}?:0;val sh=sr?.let{it[3]-it[1]}?:0
            val scoreTop=if(sw>=8&&sh>=8)sh+8 else 0
            val mw=max(max(bw,tw),if(scoreTop>0)sw else 0);val mh=scoreTop+bh+8+th
            require(mw in 8..768&&mh in 8..1000)
            val pixels=IntArray(mw*mh){0x0c0c0c}
            fun place(r:IntArray,cw:Int,ch:Int,top:Int){for(y in 0 until ch)
                System.arraycopy(p,(r[1]+y)*w+r[0],pixels,(top+y)*mw+(mw-cw)/2,cw)}
            if(scoreTop>0&&sr!=null)place(sr,sw,sh,0)
            place(b,bw,bh,scoreTop);place(t,tw,th,scoreTop+bh+8)
            WbEvidenceImage(mw,mh,null,pixels)
        }.getOrNull()
        fun capture(w:Int,h:Int,p:IntArray,board:WbRect,tray:WbRect,rotation:Int):WbEvidenceImage?{
            if(w !in 160..768 || h !in 160..768 || p.size!=w*h || rotation !in 0..3 ||
                !board.valid || !tray.valid || board.overlaps(tray))return null
            fun crop(r:WbRect):Triple<Int,Int,ByteArray>{
                val x0=ceil(r.left*w).toInt();val x1=floor(r.right*w).toInt()
                val y0=ceil(r.top*h).toInt();val y1=floor(r.bottom*h).toInt()
                val cw=x1-x0;val ch=y1-y0
                require(cw>=8 && ch>=8)
                val rw=if(rotation%2==0)cw else ch;val rh=if(rotation%2==0)ch else cw
                val out=ByteArray(rw*rh)
                for(y in 0 until ch)for(x in 0 until cw){
                    val (dx,dy)=when(rotation){0->x to y;1->(ch-1-y) to x;2->(cw-1-x) to (ch-1-y);else->y to (cw-1-x)}
                    out[dy*rw+dx]=p[(y0+y)*w+x0+x].toByte()
                }
                return Triple(rw,rh,out)
            }
            return runCatching{
                val (bw,bh,b)=crop(board);val(tw,th,t)=crop(tray)
                val mw=max(bw,tw);val mh=bh+8+th
                require(mw in 8..768 && mh in 8..768)
                val out=ByteArray(mw*mh){12}
                fun place(cw:Int,ch:Int,a:ByteArray,top:Int){
                    for(y in 0 until ch)System.arraycopy(a,y*cw,out,(top+y)*mw+(mw-cw)/2,cw)
                }
                place(bw,bh,b,0);place(tw,th,t,bh+8)
                WbEvidenceImage(mw,mh,out)
            }.getOrNull()
        }
        /** Minimal valid noninterlaced 8-bit grayscale PNG; no metadata, text,
         * profile, EXIF, unknown chunks or hidden user content. */
        private fun encode(w:Int,h:Int,p:ByteArray):ByteArray{
            val compressed=ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use{d->
                for(y in 0 until h){d.write(0);d.write(p,y*w,w)}
            }
            return ByteArrayOutputStream().also{buffer->
                DataOutputStream(buffer).use{o->
                    o.write(byteArrayOf(-119,80,78,71,13,10,26,10))
                    fun chunk(type:String,data:ByteArray){
                        val name=type.toByteArray(Charsets.US_ASCII)
                        o.writeInt(data.size);o.write(name);o.write(data)
                        val crc=CRC32().apply{update(name);update(data)};o.writeInt(crc.value.toInt())
                    }
                    val ihdr=ByteArrayOutputStream().also{b->DataOutputStream(b).use{d->
                        d.writeInt(w);d.writeInt(h);d.writeByte(8);d.writeByte(0);d.writeByte(0);d.writeByte(0);d.writeByte(0)
                    }}.toByteArray()
                    chunk("IHDR",ihdr);chunk("IDAT",compressed.toByteArray());chunk("IEND",ByteArray(0))
                }
            }.toByteArray()
        }
    }
}
