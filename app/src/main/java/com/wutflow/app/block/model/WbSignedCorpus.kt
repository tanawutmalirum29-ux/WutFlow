package com.wutflow.app.block.model

import com.wutflow.app.block.simulator.*
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.PublicKey
import java.security.Signature
import java.util.zip.ZipInputStream

/** Independently reviewed compact real corpus proof. Inferred live candidates
 * are never directly passed into WbRuleGate; only the APK-pinned signed proof
 * with actual-visible-evidence attestation, real refill/end, checked masks
 * and exact cross-checked replays may unlock local intelligence.
 */
internal data class WbCorpusPackage(val manifest:ByteArray,val signature:ByteArray){
    init{require(manifest.size in 1..262_144 && signature.size in 1..1_024)}
    companion object{
        fun readZip(input:InputStream):WbCorpusPackage?=runCatching{
            val compressed=ByteArrayOutputStream();val buffer=ByteArray(4096)
            while(true){val n=input.read(buffer);if(n<0)break;require(compressed.size()+n<=300_000);compressed.write(buffer,0,n)}
            val parts=linkedMapOf<String,ByteArray>()
            val limits=mapOf("manifest.json" to 262_144,"manifest.sig" to 1024)
            ZipInputStream(ByteArrayInputStream(compressed.toByteArray())).use{zip->
                while(true){
                    val entry=zip.nextEntry?:break;val max=limits[entry.name]?:error("Unexpected corpus member")
                    require(!entry.isDirectory && entry.name !in parts)
                    val out=ByteArrayOutputStream()
                    while(true){val n=zip.read(buffer);if(n<0)break;require(out.size()+n<=max);out.write(buffer,0,n)}
                    parts[entry.name]=out.toByteArray();zip.closeEntry()
                }
            }
            require(parts.keys==limits.keys)
            WbCorpusPackage(parts.getValue("manifest.json"),parts.getValue("manifest.sig"))
        }.getOrNull()
    }
}
internal data class WbVerifiedCorpus(val result:CorpusGateResult,val compatibility:WbModelCompatibility,val datasetSha256:String,
    val masks:Set<String>,val evidenceDigests:Map<String,String>)
internal class WbCorpusVerifier(private val key:PublicKey?){
    fun verify(input:WbCorpusPackage,profile:String,localConfirmed:Set<String>):WbVerifiedCorpus{
        val manifest=input.manifest.copyOf();val signature=input.signature.copyOf()
        val public=key?:error("No pinned WB key")
        val verifier=Signature.getInstance(WbModelFormat.signAlgorithm(public))
        verifier.initVerify(public);verifier.update(manifest);require(verifier.verify(signature)){"Invalid corpus signature"}
        with(WbModelFormat){
            val o=objectOf(manifest)
            val fields=setOf("schema","kind","profile_id","validation_status","runtime","dataset_sha256","registry_sha256","rule_sha256",
                "registry","rule_evidence","refill_verified","game_over_verified","refill_evidence","game_over_evidence","counts")
            require(WbModelFormat.fields(o)==fields && integer(o,"schema")==1 && string(o,"kind")=="wb_verified_corpus" &&
                string(o,"validation_status")=="verified" && integer(o,"runtime")==RUNTIME && id(o,"profile_id")==profile)
            require(o.get("refill_verified")==true && o.get("game_over_verified")==true)
            val dataset=digest(o,"dataset_sha256")
            val compat=WbModelCompatibility(profile,digest(o,"rule_sha256"),digest(o,"registry_sha256"),datasetSha256=dataset)
            val array=o.getJSONArray("registry");require(array.length() in 1..256)
            val evidence=linkedMapOf<String,String>();val entries=ArrayList<ConfirmedMask>()
            for(i in 0 until array.length()){
                val r=array.getJSONObject(i)
                require(WbModelFormat.fields(r)==setOf("id","mask","evidence_sha256","review_provenance"))
                val mask=string(r,"mask");SimShape.parse(mask)
                val shapeId=digest(r,"id")
                // Cloud ID uses profile + NUL + exact normalized orientation.
                require(shapeId==sha256((profile+"\u0000"+mask).toByteArray(Charsets.UTF_8)))
                require(string(r,"review_provenance")=="user_tap_on_game_overlay")
                val proof=digest(r,"evidence_sha256")
                require(evidence.put(mask,proof)==null)
                entries+=ConfirmedMask(profile,mask,"confirmed","user_tap_on_game_overlay",proof)
            }
            require(localConfirmed.all{it in evidence}){"Current owner-confirmed masks require newer corpus"}
            val hashes=mutableSetOf<String>()
            fun reviewed(r:org.json.JSONObject):String{
                require(string(r,"source")=="real" && string(r,"review_status")=="verified" &&
                    string(r,"review_attestation")=="actual_visible_evidence_reviewed")
                val h=digest(r,"evidence_sha256");require(hashes.add(h)){"Duplicate reviewed evidence"}
                return h
            }
            val rules=o.getJSONArray("rule_evidence");require(rules.length() in 4..256)
            val transitions=(0 until rules.length()).map{i->
                val r=rules.getJSONObject(i)
                require(WbModelFormat.fields(r)==setOf("session_id","evidence_sha256","before","after","mask","x","y",
                    "row_mask","col_mask","source","review_status","review_attestation"))
                val h=reviewed(r)
                ObservedRuleTransition(profile,id(r,"session_id"),h,h,"real",SimBoard.fromHex(string(r,"before")),
                    string(r,"mask"),integer(r,"x"),integer(r,"y"),SimBoard.fromHex(string(r,"after")),
                    integer(r,"row_mask"),integer(r,"col_mask"))
            }
            val result=WbRuleGate.verify(profile,entries,transitions)
            require(result.report.ready && result.corpus!=null){"Reviewed line-rule replay failed"}
            val refill=o.getJSONArray("refill_evidence");require(refill.length() in 1..256)
            for(i in 0 until refill.length()){
                val r=refill.getJSONObject(i)
                require(WbModelFormat.fields(r)==setOf("session_id","evidence_sha256","source","review_status",
                    "review_attestation","before_remaining","after_masks"))
                reviewed(r);id(r,"session_id");require(r.getJSONArray("before_remaining").length()==0)
                val a=r.getJSONArray("after_masks");require(a.length()==3 && (0..2).all{a.getString(it) in evidence})
            }
            val end=o.getJSONArray("game_over_evidence");require(end.length() in 1..256)
            for(i in 0 until end.length()){
                val r=end.getJSONObject(i)
                require(WbModelFormat.fields(r)==setOf("session_id","evidence_sha256","source","review_status",
                    "review_attestation","board","remaining_masks"))
                reviewed(r);id(r,"session_id");val b=SimBoard.fromHex(string(r,"board"))
                val a=r.getJSONArray("remaining_masks");require(a.length() in 1..3)
                require((0 until a.length()).all{j->
                    val mask=a.getString(j);require(mask in evidence);val shape=SimShape.parse(mask)
                    (0..8-shape.height).all{y->(0..8-shape.width).all{x->WbBitboard.apply(b,shape,x,y)==null}}
                }){"Reviewed game-over has a legal placement under rules"}
            }
            val counts=o.getJSONObject("counts")
            require(WbModelFormat.fields(counts)==setOf("confirmed_shapes","real_sessions","train_sessions","heldout_sessions",
                "rule_evidence_count","refill_evidence_count","game_over_evidence_count"))
            val real=integer(counts,"real_sessions");val train=integer(counts,"train_sessions");val held=integer(counts,"heldout_sessions")
            require(integer(counts,"confirmed_shapes")==entries.size && real>=2 && train>=1 && held>=1 && train+held==real &&
                integer(counts,"rule_evidence_count")>=rules.length() && integer(counts,"refill_evidence_count")>=refill.length() &&
                integer(counts,"game_over_evidence_count")>=end.length())
            return WbVerifiedCorpus(result,compat,dataset,evidence.keys.toSet(),evidence.toMap())
        }
    }
}
internal class WbCorpusStore(private val file:File,private val verifier:WbCorpusVerifier){
    @Synchronized fun load(profile:String,localConfirmed:Set<String>):WbVerifiedCorpus?=runCatching{
        require(file.isFile && file.length() in 16..263_200)
        val p=DataInputStream(ByteArrayInputStream(file.readBytes())).use{i->
            require(i.readInt()==0x57424331)
            fun read(max:Int):ByteArray{val n=i.readInt();require(n in 1..max && n<=i.available());return ByteArray(n).also{i.readFully(it)}}
            WbCorpusPackage(read(262_144),read(1024)).also{require(i.available()==0)}
        }
        verifier.verify(p,profile,localConfirmed)
    }.getOrNull()
    @Synchronized fun install(input:WbCorpusPackage,profile:String,localConfirmed:Set<String>):WbVerifiedCorpus?=runCatching{
        val p=WbCorpusPackage(input.manifest.copyOf(),input.signature.copyOf())
        val verified=verifier.verify(p,profile,localConfirmed)
        val bytes=ByteArrayOutputStream().also{b->DataOutputStream(b).use{o->
            o.writeInt(0x57424331)
            listOf(p.manifest,p.signature).forEach{o.writeInt(it.size);o.write(it)}
        }}.toByteArray()
        val dir=file.absoluteFile.parentFile?:error("Missing WB corpus path")
        require(dir.isDirectory || dir.mkdirs());val tmp=File.createTempFile("wb-corpus-",".tmp",dir)
        try{FileOutputStream(tmp).use{it.write(bytes);it.fd.sync()};Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}
        finally{tmp.delete()}
        verified
    }.getOrNull()
}
