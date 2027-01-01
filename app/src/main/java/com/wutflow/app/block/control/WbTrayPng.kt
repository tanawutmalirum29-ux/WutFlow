package com.wutflow.app.block.control

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Actual tray RGB pixels only, no metadata or external image. Bounded PNG
 * size matches the existing Cloud observation evidence endpoint. */
internal object WbTrayPng {
    fun encode(width:Int,height:Int,pixels:IntArray):ByteArray? {
        if(width<8||height<8||width.toLong()*height!=pixels.size.toLong())return null
        var factor=minOf(1.0,512.0/max(width,height))
        repeat(8){
            val w=(width*factor).roundToInt();val h=(height*factor).roundToInt()
            if(w<8||h<8)return null
            val compressed=ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use{d->
                val row=ByteArray(1+3*w)
                for(y in 0 until h){
                    for(x in 0 until w){
                        val rgb=pixels[(y*height/h)*width+x*width/w]
                        row[1+x*3]=(rgb shr 16).toByte();row[2+x*3]=(rgb shr 8).toByte();row[3+x*3]=rgb.toByte()
                    }
                    d.write(row)
                }
            }
            val png=ByteArrayOutputStream().also{b->DataOutputStream(b).use{o->
                o.write(byteArrayOf(-119,80,78,71,13,10,26,10))
                fun chunk(tag:String,data:ByteArray){
                    val name=tag.toByteArray(Charsets.US_ASCII)
                    o.writeInt(data.size);o.write(name);o.write(data)
                    o.writeInt(CRC32().apply{update(name);update(data)}.value.toInt())
                }
                val header=ByteArrayOutputStream().also{h0->DataOutputStream(h0).use{d->d.writeInt(w);d.writeInt(h);d.write(byteArrayOf(8,2,0,0,0))}}.toByteArray()
                chunk("IHDR",header);chunk("IDAT",compressed.toByteArray());chunk("IEND",ByteArray(0))
            }}.toByteArray()
            if(png.size<=65536)return png
            factor*=.8
        }
        return null
    }
}
