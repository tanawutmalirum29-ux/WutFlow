package com.wutflow.app.pool

import org.json.JSONObject
import java.io.DataInputStream
import java.io.File

/** Offline single-process benchmark, one fresh JVM per variant. Input is native
 * BGR decoded by wp_motion.py. Conversion and file I/O are outside scan_us.
 * Includes the left control and outline association, excludes drawing/encoding. */
object MotionReplay {
    @JvmStatic fun main(args:Array<String>) {
        val dir=File(args[0],"motion")
        val fast=when(args[1]) { "local" -> true; "full" -> false; else -> error("mode") }
        val engine=MotionScanner()
        val scratch=PoolVision.Scratch()
        val gauge=PoolGauge()
        val tracks=PoolTracks()
        for(name in listOf("fit","test","impact")) {
            val file=File(dir,"$name.json")
            if(!file.exists())continue
            val meta=JSONObject(file.readText())
            val w=meta.getInt("width")
            val h=meta.getInt("height")
            val records=meta.getJSONArray("frames")
            val bytes=ByteArray(w*h*3)
            val pixels=IntArray(w*h)
            val f=Pixels(w,h,pixels)
            var lastShot=-1
            var prior:Detection?=null
            var measured=0
            var local=0
            var ns=0L
            val contacts=mutableMapOf<Int,PoolContacts>()
            fun pass(warm:Boolean) {
                lastShot=-1
                val report=StringBuilder()
                DataInputStream(File(dir,"$name.bgr").inputStream()).use { source->
                    for(i in 0 until if(warm)minOf(records.length(),320) else records.length()) {
                        val row=records.getJSONArray(i)
                        val shot=row.getInt(0)
                        val ms=row.getLong(1)
                        if(shot!=lastShot) {
                            tracks.reset()
                            prior=null
                            lastShot=shot
                        }
                        source.readFully(bytes)
                        for(k in pixels.indices) {
                            val j=k*3
                            pixels[k]=0xff000000.toInt() or ((bytes[j+2].toInt() and 255) shl 16) or
                                ((bytes[j+1].toInt() and 255) shl 8) or (bytes[j].toInt() and 255)
                        }
                        val start=System.nanoTime()
                        val solo=name!="impact"
                        val audit:FrameAudit
                        val raw=if(fast) {
                            engine.read(f,ms,prior,tracks,true,solo).also { audit=engine.audit }
                        } else {
                            audit=FrameAudit()
                            PoolVision.detect(f,audit,scratch,true,soloStroke=solo)
                        }
                        gauge.read(f,raw,ms)
                        val d=if(raw==null || engine.local) raw else AimDrillVision(f,audit.felt).read(raw)
                        val detected=d?.let { tracks.update(it,ms,true) }
                        prior=detected
                        val elapsed=System.nanoTime()-start
                        if(warm)continue
                        val cue=detected?.balls?.singleOrNull{it.number==0 && !it.remembered && it.confidence>=.74}
                        if(cue!=null)measured++
                        if(engine.local)local++
                        ns+=elapsed
                        val hits=contacts.getOrPut(shot){PoolContacts()}
                        if(cue==null || detected==null || tracks.incomplete) hits.gap()
                        else {
                            val clean=detected.balls.none{it.number==null && (it.center-cue.center).length()<cue.radius*4}
                            if(!clean) hits.gap() else hits.observe(row.getInt(2),mapOf(0 to Ball(0,cue.center,cue.radius)),
                                detected.pockets,detected.table.h)
                        }
                        report.append("$shot,${row.getInt(2)},$elapsed,${if(engine.local)1 else 0}")
                        for((j,b) in detected?.balls.orEmpty().withIndex()) {
                            report.append(",${tracks.keys[j]},${if(b===cue)0 else 1},${b.center.x},${b.center.y}")
                        }
                        report.append('\n')
                    }
                    if(!warm)check(source.read()==-1)
                }
                if(!warm)File(dir,"$name-${args[1]}.csv").writeText(report.toString())
            }
            if(name=="fit")pass(true)
            pass(false)
            val events=JSONObject()
            for((index,c) in contacts)events.put(index.toString(),c.result())
            File(dir,"$name-${args[1]}-banks.json").writeText(events.toString())
            println("$name ${args[1]} frames=${records.length()} local=$local cue=$measured ms=${ns/1e6/records.length()}")
        }
    }
}
