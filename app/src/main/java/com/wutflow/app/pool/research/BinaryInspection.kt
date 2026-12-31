package com.wutflow.app.pool.research

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlin.math.log2

internal fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
internal fun json(vararg fields: Pair<String,Any?>) = JSONObject().apply {
    for ((key,value) in fields) put(key,value ?: JSONObject.NULL)
}

/** Only the installed archives and payloads provided by PackageManager. Never load a library. */
internal object BinaryInspection {
    private const val PRIOR = "libgame-BPM-GooglePlay-Gold-Release-Module-4100.so"
    private const val MAX_EXPANDED = 4L*1024*1024*1024
    private const val MAX_ENTRIES = 100_000

    fun inspect(input:InputStream, limit:Long = Long.MAX_VALUE):JSONObject {
        val head=ByteArray(64)
        val digest=MessageDigest.getInstance("SHA-256")
        val counts=LongArray(256)
        val crc=CRC32()
        val buf=ByteArray(65536)
        var size=0L
        while (true) {
            val n=input.read(buf)
            if (n<0) break
            check(size+n<=limit) { "size limit" }
            if (size<head.size) buf.copyInto(head,size.toInt(),0,minOf(n,head.size-size.toInt()))
            digest.update(buf,0,n)
            crc.update(buf,0,n)
            for (i in 0 until n) counts[buf[i].toInt() and 255]++
            size+=n
        }
        val header=head.copyOf(minOf(64L,size).toInt())
        val entropy=counts.filter { it>0 }.sumOf { val p=it.toDouble()/size; -p*log2(p) }
        return json("size" to size,"header_hex" to header.hex(),"sha256" to digest.digest().hex(),
            "entropy_bits_per_byte" to entropy.takeIf { size>0 },"crc32" to crc.value,"format" to format(header,size))
    }

    private fun format(h:ByteArray,size:Long):JSONObject {
        val magic=h.take(4).toByteArray().hex()
        if (magic!="7f454c46") return json("type" to when(magic) {
            "504b0304","504b0506" -> "ZIP_MAGIC"
            "6465780a" -> "DEX_MAGIC"
            else -> "UNRECOGNIZED"
        },"elf" to "NO_MAGIC")
        val bits=when(h.getOrNull(4)?.toInt()) { 1 -> 32; 2 -> 64; else -> 0 }
        val order=h.getOrNull(5)?.toInt()
        val result=json("type" to "ELF_MAGIC","bits" to bits,"elf" to "INVALID_OR_TRUNCATED_HEADER")
        val wide=bits==64
        val length=if (wide) 64 else 52
        if (bits==0 || order !in 1..2 || h.size<length || h[6].toInt()!=1) return result
        val b=ByteBuffer.wrap(h).order(if (order==1) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        fun ushort(i:Int)=b.getShort(i).toInt() and 65535
        fun offset(i:Int)=if (wide) b.getLong(i) else b.getInt(i).toLong() and 0xffffffffL
        val at=if (wide) 52 else 40
        val ph=offset(if (wide) 32 else 28)
        val sh=offset(if (wide) 40 else 32)
        val num=ushort(at+4)
        val sections=ushort(at+8)
        result.put("machine",ushort(18)).put("object_type",ushort(16)).put("byte_order",b.order().toString())
        if (ushort(at)!=length || b.getInt(20)!=1) return result
        if (num==65535 || sections==0 && sh!=0L) return result.put("elf","EXTENDED_INDEX_UNCHECKED")
        fun fits(start:Long,n:Int,entry:Int,expected:Int)=n==0 ||
            (entry==expected && start>=length && start<=size-n.toLong()*entry)
        if (!fits(ph,num,ushort(at+2),if (wide) 56 else 32) ||
            !fits(sh,sections,ushort(at+6),if (wide) 64 else 40)) return result
        return result.put("elf","HEADER_AND_TABLE_BOUNDS_OK")
            .put("arm64_shared_header",wide && order==1 && ushort(18)==183 && ushort(16)==3 && num>0)
    }

    fun archive(file:File,name:String):JSONObject {
        val libs=JSONArray()
        val result=json("apk" to name,"libraries" to libs,"integrity" to "INCOMPLETE")
        try {
            result.put("file",file.inputStream().use { inspect(it) })
            ZipFile(file).use { zip ->
                check(zip.size()<=MAX_ENTRIES)
                val structure=MessageDigest.getInstance("SHA-256")
                val buf=ByteArray(65536)
                var expanded=0L
                var checked=0
                var failures=0
                val names=HashSet<String>()
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    check(names.add(entry.name))
                    structure.update((entry.name+"\u0000"+entry.method+"\n").toByteArray())
                    check(entry.size in 0..(MAX_EXPANDED-expanded))
                    var n=0L
                    val crc=CRC32()
                    var library:JSONObject?=null
                    zip.getInputStream(entry).use { stream ->
                        if (entry.name.endsWith(".so",true)) {
                            check(libs.length()<2048)
                            library=inspect(stream,entry.size).apply {
                                put("entry",entry.name)
                                if (entry.name.substringAfterLast('/')==PRIOR)
                                    put("matches_reported_size_only",getLong("size")==81720512L)
                            }
                            n=requireNotNull(library).getLong("size")
                            libs.put(library)
                        } else {
                            while (true) {
                                val count=stream.read(buf)
                                if (count<0) break
                                n+=count
                                check(n<=entry.size)
                                crc.update(buf,0,count)
                            }
                        }
                    }
                    val ok=n==entry.size && (library?.getLong("crc32") ?: crc.value)==entry.crc
                    library?.put("size_crc_ok",ok)
                    if (!ok) failures++
                    expanded+=n
                    checked++
                }
                result.put("entries_checked",checked).put("entry_layout_sha256",structure.digest().hex())
                    .put("crc_failures",failures).put("integrity",if (failures==0) "SIZE_CRC_OK" else "FAILED")
            }
        } catch (e:Exception) {
            result.put("error",e.javaClass.simpleName)
        }
        return result
    }

    fun compare(old:JSONArray,current:JSONArray):JSONObject {
        fun index(apks:JSONArray)=buildMap {
            for (i in 0 until apks.length()) {
                val apk=apks.getJSONObject(i)
                val key=apk.getString("apk")
                put(key,apk.optString("entry_layout_sha256"))
                val libs=apk.getJSONArray("libraries")
                for (j in 0 until libs.length()) {
                    val lib=libs.getJSONObject(j)
                    put(key+"/"+lib.getString("entry"),lib.getString("sha256"))
                }
            }
        }
        val a=index(old)
        val b=index(current)
        return json("added" to JSONArray(b.keys-a.keys),"removed" to JSONArray(a.keys-b.keys),
            "layout_or_library_changed" to JSONArray(b.keys.filter { it in a && a[it]!=b[it] }))
    }
}
