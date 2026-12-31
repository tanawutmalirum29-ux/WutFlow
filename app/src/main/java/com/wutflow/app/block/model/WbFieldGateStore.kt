package com.wutflow.app.block.model

import com.wutflow.app.block.control.WbSceneGuard
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.PublicKey
import java.util.zip.ZipInputStream

/** Separately signed local input certificate, bound to exact device/profile
 * and independent field results. This is not the model pack and does not
 * start Auto Play. Existing gate remains if any import fails.
 */
internal data class WbFieldGatePackage(val manifest:ByteArray,val signature:ByteArray,val scene:ByteArray){
    init{
        require(manifest.size in 1..WbModelFormat.MAX_MANIFEST &&
            signature.size in 1..WbModelFormat.MAX_SIGNATURE && scene.size in 1..16_384)
    }
    companion object {
        /** User-selected inert ZIP, no extraction, exact member allowlist and bounded compressed/uncompressed bytes. */
        fun readZip(input:InputStream):WbFieldGatePackage?=runCatching{
            val out=ByteArrayOutputStream(); val buf=ByteArray(2048)
            while(true){val n=input.read(buf);if(n<0)break;require(out.size()+n<=65_536);out.write(buf,0,n)}
            val parts=linkedMapOf<String,ByteArray>()
            val limits=mapOf("manifest.json" to WbModelFormat.MAX_MANIFEST,"manifest.sig" to WbModelFormat.MAX_SIGNATURE,"scene.json" to 16_384)
            ZipInputStream(ByteArrayInputStream(out.toByteArray())).use{zip->
                while(true){val entry=zip.nextEntry?:break;val max=limits[entry.name]?:error("Unexpected gate member")
                    require(!entry.isDirectory && entry.name !in parts)
                    val member=ByteArrayOutputStream();while(true){val n=zip.read(buf);if(n<0)break;require(member.size()+n<=max);member.write(buf,0,n)}
                    parts[entry.name]=member.toByteArray();zip.closeEntry()
                }
            }
            require(parts.keys==limits.keys)
            WbFieldGatePackage(parts.getValue("manifest.json"),parts.getValue("manifest.sig"),parts.getValue("scene.json"))
        }.getOrNull()
    }
}
internal data class WbInstalledGate(val certificate:WbPlayGate,val guard:WbSceneGuard)
internal class WbFieldGateStore(private val file:File,private val key:PublicKey?){
    private fun verified(p:WbFieldGatePackage,scope:WbPlayExpectations,now:Long):WbInstalledGate{
        val gate=WbPlayGate.verify(p.manifest,p.signature,key,scope,now)?:error("WB field gate signature/scope invalid")
        val guard=WbSceneGuard.parse(p.scene,gate.sceneGuardSha256)?:error("WB scene guard integrity failure")
        return WbInstalledGate(gate,guard)
    }
    @Synchronized fun open(scope:WbPlayExpectations,now:Long):WbInstalledGate?=runCatching{
        require(file.isFile && file.length() in 20..34_000)
        val p=DataInputStream(ByteArrayInputStream(file.readBytes())).use{i->
            require(i.readInt()==MAGIC)
            fun read(max:Int):ByteArray{val n=i.readInt();require(n in 1..max && n<=i.available());return ByteArray(n).also{i.readFully(it)}}
            WbFieldGatePackage(read(WbModelFormat.MAX_MANIFEST),read(WbModelFormat.MAX_SIGNATURE),read(16_384)).also{require(i.available()==0)}
        }
        verified(p,scope,now)
    }.getOrNull()
    @Synchronized fun install(input:WbFieldGatePackage,scope:WbPlayExpectations,now:Long):WbInstalledGate?=runCatching{
        val p=WbFieldGatePackage(input.manifest.copyOf(),input.signature.copyOf(),input.scene.copyOf())
        val verified=verified(p,scope,now)
        val bytes=ByteArrayOutputStream().also{b->DataOutputStream(b).use{o->
            o.writeInt(MAGIC)
            listOf(p.manifest,p.signature,p.scene).forEach{o.writeInt(it.size);o.write(it)}
        }}.toByteArray()
        val dir=file.absoluteFile.parentFile?:error("No field gate parent")
        require(dir.isDirectory || dir.mkdirs())
        val tmp=File.createTempFile("wb-gate-",".tmp",dir)
        try{
            FileOutputStream(tmp).use{it.write(bytes);it.fd.sync()}
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{tmp.delete()}
        verified
    }.getOrNull()
    private companion object{const val MAGIC=0x57424731}
}
