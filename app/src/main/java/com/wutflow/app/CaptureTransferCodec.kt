package com.wutflow.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CaptureTransfer(val metadata: String, val entries: Map<String, ByteArray>)
data class CaptureTransferIds(val templateIds: Map<String,String>, val referenceIds: Map<String,String>)

internal data class PortableCaptureAssets(val templates: List<CaptureTemplate>, val referenceIds: List<String>,
    val referenceDimensions: Map<String,Pair<Int,Int>>)
data class CaptureTransferDescription(val templateIds: Set<String>, val referenceIds: Set<String>,
    val referenceDimensions: Map<String,Pair<Int,Int>>)

/**
 * Pure, versioned asset manifest and PNG validator for the local ZIP transfer.
 * The archive reader must independently bound uncompressed entries; this
 * codec validates the entire exact entry set, paths, sizes, hashes, PNG CRCs,
 * dimensions, and bounded zlib expansion before Android decodes anything.
 */
object CaptureTransferCodec {
    const val VERSION = 1
    const val MAX_METADATA_BYTES = 256 * 1024
    const val MAX_TOTAL_BYTES = 16 * 1024 * 1024
    const val MAX_SAMPLE_BYTES = 1024 * 1024
    const val MAX_REFERENCE_BYTES = 8 * 1024 * 1024
    const val MAX_TEMPLATES = 32
    const val MAX_VARIANTS = 5
    const val MAX_REFERENCES = 8
    const val MAX_ENTRIES = MAX_TEMPLATES * MAX_VARIANTS + MAX_REFERENCES
    private val uuid = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    private val sampleName = Regex("$uuid\\.png")
    private val referenceName = Regex("[0-9]{1,19}-$uuid\\.png")
    private val templateId = Regex("[A-Za-z0-9_-]{1,100}")
    private data class PngInfo(val width: Int,val height: Int)
    fun isSampleName(name:String):Boolean = sampleName.matches(name)
    fun isReferenceName(name:String):Boolean = referenceName.matches(name) && CaptureMode.analysisEligible(name)
    fun entryLimit(path:String):Int? = when {
        path.startsWith("templates/") && isSampleName(path.removePrefix("templates/")) -> MAX_SAMPLE_BYTES
        path.startsWith("references/") && isReferenceName(path.removePrefix("references/")) -> MAX_REFERENCE_BYTES
        else -> null
    }
    private fun sha256(data:ByteArray):String = MessageDigest.getInstance("SHA-256").digest(data)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }
    private fun roi(r:NormalizedRoi):JSONObject = JSONObject().put("l",r.left).put("t",r.top).put("r",r.right).put("b",r.bottom)
    private fun readRoi(o:JSONObject):NormalizedRoi {
        o.exact("l","t","r","b")
        return NormalizedRoi(o.number("l"),o.number("t"),o.number("r"),o.number("b")).also { require(it.valid()) }
    }
    private fun JSONObject.exact(vararg keys:String) = require(this.keys().asSequence().toSet() == keys.toSet())
    private fun JSONObject.string(name:String):String = get(name) as? String ?: error("Expected string")
    private fun JSONObject.number(name:String):Double = (get(name) as? Number ?: error("Expected number")).toDouble().also { require(it.isFinite()) }
    private fun JSONObject.integer(name:String):Int = number(name).let { require(it == it.toInt().toDouble());it.toInt() }
    private fun label(s:String):String = s.also { require(it.isNotBlank() && it.length <= 60 && it.none { c->c.code<32 }) }
    private fun safeJson(source:String):JSONObject {
        require(source.toByteArray(Charsets.UTF_8).size <= MAX_METADATA_BYTES)
        val stack=ArrayDeque<Char>()
        var quoted=false;var escaped=false
        for(c in source) {
            if(quoted) {
                when {
                    escaped -> escaped=false
                    c=='\\' -> escaped=true
                    c=='"' -> quoted=false
                    c.code<32 -> error("Control character")
                }
            } else when(c) {
                '"' -> quoted=true
                '{','[' -> { stack.addLast(c); require(stack.size<=12) }
                '}',']' -> require(stack.removeLastOrNull() == if(c=='}')'{' else '[')
                in " \t\r\n:,-+.0123456789eEtruefalsn" -> Unit
                else -> error("Invalid JSON")
            }
        }
        require(!quoted && !escaped && stack.isEmpty())
        val tokener=JSONTokener(source)
        val result=tokener.nextValue() as? JSONObject ?: error("Expected JSON object")
        require(tokener.nextClean()=='\u0000')
        return result
    }

    /** Produce metadata only for explicitly chosen entries. Validates before returning. */
    internal fun encode(templates:List<CaptureTemplate>, entries:Map<String,ByteArray>):CaptureTransfer {
        require(entries.size<=MAX_ENTRIES && entries.values.sumOf { it.size.toLong() }<=MAX_TOTAL_BYTES)
        val assets=JSONObject()
        for((path,bytes) in entries) {
            val info=validateEntry(path,bytes)
            assets.put(path,JSONObject().put("size",bytes.size).put("sha256",sha256(bytes))
                .put("width",info.width).put("height",info.height))
        }
        val ts=JSONArray()
        for(t in templates) {
            val variants=JSONArray()
            for(v in t.variants) variants.put(JSONObject().put("path","templates/${v.filename}")
                .put("sourceWidth",v.sourceWidth).put("sourceHeight",v.sourceHeight).put("crop",roi(v.crop)))
            ts.put(JSONObject().put("id",t.id).put("name",t.name).put("profile",t.profile)
                .put("threshold",t.threshold).put("roi",roi(t.roi)).put("variants",variants))
        }
        val references=JSONArray(entries.keys.filter { it.startsWith("references/") }
            .map { it.removePrefix("references/") })
        val metadata=JSONObject().put("version",VERSION).put("templates",ts)
            .put("references",references).put("assets",assets).toString()
        val transfer=CaptureTransfer(metadata,entries.toMap())
        parse(transfer)
        return transfer
    }

    /** Null for malformed, unsupported or mismatched payload. Import rechecks. */
    fun decode(metadata:String,entries:Map<String,ByteArray>):CaptureTransfer? =
        try { CaptureTransfer(metadata,entries.toMap()).also { parse(it) } }
        catch (_:Exception) { null }

    fun describe(transfer: CaptureTransfer): CaptureTransferDescription {
        val p=parse(transfer)
        return CaptureTransferDescription(p.templates.map { it.id }.toSet(),p.referenceIds.toSet(),p.referenceDimensions)
    }
    internal fun parse(transfer:CaptureTransfer):PortableCaptureAssets {
        require(transfer.entries.size<=MAX_ENTRIES)
        var bytes=0L
        for((path,value) in transfer.entries) {
            val limit=entryLimit(path) ?: error("Unsupported image entry")
            require(value.size in 1..limit)
            bytes+=value.size
            require(bytes<=MAX_TOTAL_BYTES)
        }
        val root=safeJson(transfer.metadata)
        root.exact("version","templates","references","assets")
        require(root.integer("version")==VERSION)
        val assets=root.getJSONObject("assets")
        require(assets.keys().asSequence().toSet()==transfer.entries.keys)
        val dimensions=HashMap<String,PngInfo>()
        for((path,value) in transfer.entries) {
            val stated=assets.getJSONObject(path)
            stated.exact("size","sha256","width","height")
            require(stated.integer("size")==value.size && stated.string("sha256")==sha256(value))
            val info=validateEntry(path,value)
            require(stated.integer("width")==info.width && stated.integer("height")==info.height)
            dimensions[path]=info
        }
        val used=HashSet<String>()
        val ts=root.getJSONArray("templates");require(ts.length()<=MAX_TEMPLATES)
        val templates=List(ts.length()) { i ->
            val o=ts.getJSONObject(i)
            o.exact("id","name","profile","threshold","roi","variants")
            val id=o.string("id");require(templateId.matches(id))
            val name=label(o.string("name"));val profile=label(o.string("profile"))
            val threshold=o.number("threshold");require(threshold in .5..1.0)
            val variants=o.getJSONArray("variants");require(variants.length() in 1..MAX_VARIANTS)
            CaptureTemplate(id,name,profile,threshold,readRoi(o.getJSONObject("roi")),List(variants.length()) { j ->
                val v=variants.getJSONObject(j);v.exact("path","sourceWidth","sourceHeight","crop")
                val path=v.string("path");require(path.startsWith("templates/") && used.add(path))
                val image=dimensions[path] ?: error("Missing template image")
                val w=v.integer("sourceWidth");val h=v.integer("sourceHeight")
                require(w in 1..2560 && h in 1..2560)
                val crop=readRoi(v.getJSONObject("crop"))
                val cropW=(crop.right-crop.left)*w;val cropH=(crop.bottom-crop.top)*h
                require(cropW>=11.99 && cropH>=11.99)
                val scale=min(1.0,VisionMatcher.MAX_EDGE/max(cropW,cropH))
                require(abs(image.width-(cropW*scale).roundToInt().coerceAtLeast(1))<=1 &&
                    abs(image.height-(cropH*scale).roundToInt().coerceAtLeast(1))<=1) { "Template crop geometry mismatch" }
                CaptureVariant(path.removePrefix("templates/"),w,h,crop)
            })
        }
        require(templates.map { it.id }.toSet().size==templates.size)
        require(templates.map { it.name }.toSet().size==templates.size)
        require(templates.map { it.profile }.toSet().size<=1) { "Select a single profile only" }
        val rs=root.getJSONArray("references");require(rs.length()<=MAX_REFERENCES)
        val refs=List(rs.length()) { i ->
            val name=rs.get(i) as? String ?: error("Invalid reference name")
            require(isReferenceName(name))
            val path="references/$name";require(dimensions.containsKey(path) && used.add(path))
            name
        }
        require(used==transfer.entries.keys) { "Unreferenced image entry" }
        return PortableCaptureAssets(templates,refs,refs.associateWith { name ->
            val d=dimensions.getValue("references/$name");d.width to d.height
        })
    }

    private fun validateEntry(path:String,bytes:ByteArray):PngInfo {
        val limit=entryLimit(path) ?: error("Unsafe entry path")
        require(bytes.size in 1..limit)
        val cap=if(path.startsWith("templates/")) VisionMatcher.MAX_EDGE else 2560
        return inspectPng(bytes,cap)
    }
    private fun inspectPng(bytes:ByteArray,cap:Int):PngInfo {
        val signature=intArrayOf(137,80,78,71,13,10,26,10)
        require(bytes.size>=45 && signature.indices.all { (bytes[it].toInt() and 255)==signature[it] })
        fun u32(at:Int):Long {
            require(at>=0 && at<=bytes.size-4)
            return (0..3).fold(0L) { a,j -> (a shl 8) or (bytes[at+j].toLong() and 255L) }
        }
        var offset=8;var width=0;var height=0
        var expected=0L;var inflated=0L
        var idat=false;var idatEnded=false;var indexed=false;var palette=false;var ended=false
        val inflater=Inflater()
        val output=ByteArray(8192)
        try {
            while(offset<bytes.size) {
                require(bytes.size-offset>=12)
                val n=u32(offset);require(n<=bytes.size-offset-12L)
                val len=n.toInt();val data=offset+8
                val type=String(bytes,offset+4,4,Charsets.US_ASCII)
                require(type.length==4 && type.all { it in 'A'..'Z'||it in 'a'..'z' })
                val crc=CRC32().also { it.update(bytes,offset+4,len+4) }
                require(crc.value==u32(data+len))
                if(offset==8) require(type=="IHDR")
                if(idat && type!="IDAT") idatEnded=true
                when(type) {
                    "IHDR" -> {
                        require(offset==8 && len==13)
                        width=u32(data).also { require(it in 1..cap.toLong()) }.toInt()
                        height=u32(data+4).also { require(it in 1..cap.toLong()) }.toInt()
                        val depth=bytes[data+8].toInt() and 255;val color=bytes[data+9].toInt() and 255
                        val channels=when(color) {
                            0->{require(depth in listOf(1,2,4,8,16));1}
                            2->{require(depth==8||depth==16);3}
                            3->{require(depth in listOf(1,2,4,8));indexed=true;1}
                            4->{require(depth==8||depth==16);2}
                            6->{require(depth==8||depth==16);4}
                            else->error("Unsupported PNG color")
                        }
                        require(bytes[data+10].toInt()==0&&bytes[data+11].toInt()==0)
                        val interlace=bytes[data+12].toInt()
                        require(interlace in 0..1)
                        fun scanlines(sx:Int,sy:Int,dx:Int,dy:Int):Long {
                            val w=if(width<=sx)0 else (width-sx+dx-1)/dx
                            val h=if(height<=sy)0 else (height-sy+dy-1)/dy
                            return if(w==0||h==0)0 else ((w.toLong()*channels*depth+7)/8+1)*h
                        }
                        expected=if(interlace==0)scanlines(0,0,1,1)
                        else scanlines(0,0,8,8)+scanlines(4,0,8,8)+scanlines(0,4,4,8)+
                            scanlines(2,0,4,4)+scanlines(0,2,2,4)+scanlines(1,0,2,2)+scanlines(0,1,1,2)
                    }
                    "PLTE" -> { require(!idat&&!palette&&len in 3..768&&len%3==0);palette=true }
                    "IDAT" -> {
                        require(width>0&&!idatEnded&&(!indexed||palette))
                        idat=true
                        if(len>0) {
                            require(!inflater.finished() && inflater.needsInput())
                            inflater.setInput(bytes,data,len)
                            while(!inflater.finished()) {
                                val got=inflater.inflate(output)
                                inflated+=got
                                require(inflated<=expected&&!inflater.needsDictionary())
                                if(got==0) {
                                    require(inflater.needsInput()||inflater.finished())
                                    break
                                }
                            }
                            if(inflater.finished())require(inflater.remaining==0)
                        }
                    }
                    "IEND" -> { require(len==0&&idat&&inflater.finished()&&inflated==expected);ended=true }
                    // Only small, non-compressed rendering ancillary metadata
                    // is needed by our PNGs. Reject embedded text/profiles,
                    // APNG, EXIF, and unknown chunks rather than allowing
                    // another decompression channel or hidden private data.
                    "sRGB" -> require(len==1)
                    "gAMA" -> require(len==4)
                    "cHRM" -> require(len==32)
                    "pHYs" -> require(len==9)
                    "sBIT" -> require(len in 1..4)
                    "tRNS" -> require(!idat && len in 1..256)
                    "bKGD" -> require(len in 1..6)
                    "hIST" -> require(len in 2..512 && len%2==0)
                    "tIME" -> require(len==7)
                    else -> error("Unsupported PNG chunk")
                }
                offset=data+len+4
                if(ended)break
            }
            require(ended&&offset==bytes.size)
            return PngInfo(width,height)
        } finally { inflater.end() }
    }
}
