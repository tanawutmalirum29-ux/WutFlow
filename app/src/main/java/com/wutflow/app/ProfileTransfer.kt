package com.wutflow.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Portable, local-only profile metadata. Asset payloads are handled separately
 * by the capture store; raw screen images are never implicit in this model.
 */
data class PortableBinding(val id:String,val name:String,val profile:String,val threshold:Double,val roi:NormalizedRoi)
data class PortableProfile(
    val name:String,
    val calibration:CalibrationBook,
    val wheat:List<WheatTemplateSet>?,
    val bindings:List<PortableBinding>
) {
    fun referencedTemplates():Set<String> = wheat.orEmpty().flatMap{set->
        HayDayWheatInspector.knownStates.mapNotNull{set.idFor(it)}
    }.toSet()
    fun referencedImages():Set<String> = calibration.viewports.mapNotNull{it.referenceId}.toSet()
}

object PortableProfileJson {
    const val VERSION=1
    const val MAX_BYTES=768*1024
    private val idPattern=Regex("[A-Za-z0-9._-]{1,100}")
    fun valid(profile:PortableProfile):Boolean{
        if(profile.name.isBlank()||profile.name.length>64||profile.name.any{it.isISOControl()}||
            !CalibrationValidation.check(profile.calibration)||(profile.wheat!=null&&profile.wheat.size!=6)||
            (profile.wheat==null&&profile.bindings.isNotEmpty())||profile.bindings.size>18)return false
        val ids=profile.referencedTemplates()
        if(ids.any{!idPattern.matches(it)}||profile.bindings.map{it.id}.distinct().size!=profile.bindings.size||
            profile.bindings.any{it.id !in ids})return false
        return profile.bindings.all{b->
            b.name.isNotBlank()&&b.name.length<=60&&b.profile.isNotBlank()&&b.profile.length<=60&&
            b.name.none{it.isISOControl()}&&b.profile.none{it.isISOControl()}&&
            b.threshold.isFinite()&&b.threshold in .5..1.0&&b.roi.valid()
        }
    }
    fun encode(profile:PortableProfile):String{
        require(valid(profile))
        val root=JSONObject().put("version",VERSION).put("kind","wutflow-profile").put("name",profile.name)
            .put("calibration",CalibrationJson.encode(profile.calibration))
            .put("wheat",profile.wheat?.let{JSONArray(it.map(::setJson))}?:JSONObject.NULL)
            .put("bindings",JSONArray(profile.bindings.map(::bindingJson)))
        return root.toString().also{require(it.toByteArray(Charsets.UTF_8).size<=MAX_BYTES)}
    }
    fun decode(input:String):PortableProfile?{
        if(input.toByteArray(Charsets.UTF_8).size>MAX_BYTES||!safeDepth(input))return null
        return try{
            val tok=JSONTokener(input);val root=tok.nextValue() as JSONObject
            require(tok.nextClean()=='\u0000')
            root.exact("version","kind","name","calibration","wheat","bindings")
            require(root.get("version") is Number&&(root.get("version") as Number).toDouble()==VERSION.toDouble())
            require(root.string("kind")=="wutflow-profile")
            val book=CalibrationJson.decode(root.string("calibration"))?:error("Invalid calibration")
            val wheat=if(root.isNull("wheat"))null else parseSets(root.getJSONArray("wheat"))
            val b=root.getJSONArray("bindings");require(b.length()<=18)
            PortableProfile(root.string("name"),book,wheat,List(b.length()){parseBinding(b.getJSONObject(it))}).takeIf(::valid)
        }catch(_:Exception){null}
    }
    private fun safeDepth(s:String):Boolean{
        var quoted=false;var escaped=false;val stack=ArrayDeque<Char>()
        for(c in s){
            if(quoted){when{escaped->escaped=false;c=='\\'->escaped=true;c=='"'->quoted=false};continue}
            when(c){'"'->quoted=true;'{' ,'['->{stack.addLast(c);if(stack.size>12)return false}
                '}',']'->{val a=stack.removeLastOrNull()?:return false;if((c=='}'&&a!='{')||(c==']'&&a!='['))return false}}
        }
        return !quoted&&stack.isEmpty()
    }
    private fun JSONObject.exact(vararg keys:String){require(this.keys().asSequence().toSet()==keys.toSet())}
    private fun JSONObject.string(k:String)=get(k) as String
    private fun JSONObject.number(k:String)=(get(k) as Number).toDouble().also{require(it.isFinite())}
    private fun JSONObject.optionalString(k:String)=if(isNull(k))null else string(k)
    private fun setJson(s:WheatTemplateSet)=JSONObject().put("ready",s.ready?:JSONObject.NULL)
        .put("growing",s.growing?:JSONObject.NULL).put("empty",s.empty?:JSONObject.NULL)
    fun assignmentsJson(list:List<WheatTemplateSet>):String {
        require(list.size==6&&list.flatMap{HayDayWheatInspector.knownStates.mapNotNull(it::idFor)}.all{idPattern.matches(it)})
        return JSONArray(list.map(::setJson)).toString()
    }
    fun assignmentsDecode(source:String):List<WheatTemplateSet>?{
        if(source.length>16_384||!safeDepth(source))return null
        return try{val t=JSONTokener(source);val a=t.nextValue() as JSONArray;require(t.nextClean()=='\u0000');parseSets(a)}
        catch(_:Exception){null}
    }
    private fun parseSets(a:JSONArray):List<WheatTemplateSet>{
        require(a.length()==6)
        return List(6){i->val o=a.getJSONObject(i);o.exact("ready","growing","empty")
            WheatTemplateSet(o.optionalString("ready"),o.optionalString("growing"),o.optionalString("empty"))
        }.also{sets->require(sets.flatMap{HayDayWheatInspector.knownStates.mapNotNull(it::idFor)}.all{idPattern.matches(it)})}
    }
    private fun bindingJson(b:PortableBinding)=JSONObject().put("id",b.id).put("name",b.name).put("profile",b.profile)
        .put("threshold",b.threshold).put("roi",JSONObject().put("l",b.roi.left).put("t",b.roi.top).put("r",b.roi.right).put("b",b.roi.bottom))
    private fun parseBinding(o:JSONObject):PortableBinding{
        o.exact("id","name","profile","threshold","roi")
        val r=o.getJSONObject("roi");r.exact("l","t","r","b")
        return PortableBinding(o.string("id"),o.string("name"),o.string("profile"),o.number("threshold"),
            NormalizedRoi(r.number("l"),r.number("t"),r.number("r"),r.number("b")))
    }
}

/** ZIP reader never extracts paths. Every entry is a bounded in-memory payload
 * with an exact allowlist, and the asset codec separately checks hashes/PNG.
 */
object ProfileTransferZip {
    const val MANIFEST="profile.json"
    const val ASSETS="assets.json"
    const val MAX_ENTRIES=200
    const val MAX_EXPANDED=18*1024*1024
    private const val MAX_COMPRESSED=20*1024*1024
    private val assetName=Regex("(templates|references)/[A-Za-z0-9_-]{1,180}\\.png")
    data class Archive(val profile:PortableProfile,val assets:CaptureTransfer)
    fun allowed(name:String)=name==MANIFEST||name==ASSETS||assetName.matches(name)
    private fun limit(name:String):Int=when{
        name==MANIFEST->PortableProfileJson.MAX_BYTES
        name==ASSETS->512*1024
        name.startsWith("templates/")->1024*1024
        else->12*1024*1024
    }
    private class BoundedInput(private val source:InputStream):InputStream(){
        private var count=0L
        private fun count(n:Int):Int{if(n>0){count+=n;require(count<=MAX_COMPRESSED){"Compressed archive too large"}};return n}
        override fun read():Int=source.read().also{if(it>=0)count(1)}
        override fun read(b:ByteArray,off:Int,len:Int):Int=count(source.read(b,off,len))
        override fun close()=source.close()
    }
    internal fun readFiles(input:InputStream):Map<String,ByteArray>{
        val files=linkedMapOf<String,ByteArray>();var expanded=0L
        ZipInputStream(BoundedInput(input)).use{zip->
            while(true){
                val e=zip.nextEntry?:break
                require(!e.isDirectory&&allowed(e.name)&&e.name !in files&&files.size<MAX_ENTRIES){"Invalid ZIP entry"}
                val cap=limit(e.name)
                require(e.size<=cap)
                val out=ByteArrayOutputStream();val buf=ByteArray(8192)
                while(true){
                    val n=zip.read(buf);if(n<0)break
                    expanded+=n
                    require(out.size()+n<=cap&&expanded<=MAX_EXPANDED){"ZIP expansion limit"}
                    out.write(buf,0,n)
                }
                require(out.size()>0)
                files[e.name]=out.toByteArray()
                zip.closeEntry()
            }
        }
        require(files.containsKey(MANIFEST)&&files.containsKey(ASSETS)){"Missing profile manifest"}
        return files
    }
    private fun utf8(bytes:ByteArray):String{
        val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
    fun read(input:InputStream):Archive{
        val files=readFiles(input)
        val profile=PortableProfileJson.decode(utf8(files.getValue(MANIFEST)))?:error("Invalid profile manifest")
        val assets=CaptureTransferCodec.decode(utf8(files.getValue(ASSETS)),files.filterKeys{it!=MANIFEST&&it!=ASSETS})
            ?:error("Invalid image assets")
        validateAssets(profile,assets)
        return Archive(profile,assets)
    }
    fun write(output:OutputStream,archive:Archive){
        validateAssets(archive.profile,archive.assets)
        require(CaptureTransferCodec.decode(archive.assets.metadata,archive.assets.entries)!=null)
        val all=linkedMapOf(MANIFEST to PortableProfileJson.encode(archive.profile).toByteArray(Charsets.UTF_8),
            ASSETS to archive.assets.metadata.toByteArray(Charsets.UTF_8)) + archive.assets.entries
        require(all.size<=MAX_ENTRIES&&all.keys.all(::allowed)&&all.values.sumOf{it.size.toLong()}<=MAX_EXPANDED)
        ZipOutputStream(output).use{zip->all.forEach{(name,bytes)->
            require(bytes.isNotEmpty()&&bytes.size<=limit(name));zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry()
        }}
    }
    fun validateAssets(profile:PortableProfile,assets:CaptureTransfer){
        require(PortableProfileJson.valid(profile))
        val description=CaptureTransferCodec.describe(assets)
        require(profile.referencedTemplates().containsAll(description.templateIds)){"Unexpected template payload"}
        require(profile.referencedImages().containsAll(description.referenceIds)){"Unexpected reference payload"}
        val dims=description.referenceDimensions
        require(profile.calibration.viewports.all{v->
            val d=v.referenceId?.let{dims[it]};d==null||d==(v.width to v.height)
        }){"Reference dimensions mismatch"}
    }
}
data class TransferRemap(
    val copied:CalibrationBook,
    val mappedWheat:List<WheatTemplateSet>?,
    val unresolvedTemplates:Set<String>,
    val unresolvedReferences:Set<String>
)
object PortableProfileImport {
    fun remap(profile:PortableProfile,ids:CaptureTransferIds,newId:()->String={UUID.randomUUID().toString()}):TransferRemap{
        require(PortableProfileJson.valid(profile))
        // Do not infer a match from an equal old filename or template ID on the receiving device.
        val book=CalibrationBook(profile.calibration.viewports.map{v->
            v.copy(id=newId(),referenceId=v.referenceId?.let{ids.referenceIds[it]},
                groups=v.groups.map{g->g.copy(id=newId())})
        })
        require(CalibrationValidation.check(book))
        val wheat=profile.wheat?.map{s->WheatTemplateSet(s.ready?.let{ids.templateIds[it]},
            s.growing?.let{ids.templateIds[it]},s.empty?.let{ids.templateIds[it]})}
        return TransferRemap(book,wheat,profile.referencedTemplates()-ids.templateIds.keys,
            profile.referencedImages()-ids.referenceIds.keys)
    }
    fun orientation(width:Int,height:Int)=when{width>height->"LANDSCAPE";height>width->"PORTRAIT";else->"SQUARE"}
    fun dimensionsMatch(view:CalibrationViewport,width:Int,height:Int)=view.width==width&&view.height==height
}

data class SavedHayDayTransfer(
    val id:String,
    val source:PortableProfile,
    val assignments:List<WheatTemplateSet>,
    val unresolvedTemplates:Set<String>
)
class HayDayTransferPresets(context:Context){
    private val file=File(context.filesDir,"hayday-portable-presets-v1.json")
    companion object{private val gate=Any();const val MAX_PRESETS=16;private const val MAX_FILE=2*1024*1024}
    fun load():List<SavedHayDayTransfer> = synchronized(gate){read()}
    fun add(preset:SavedHayDayTransfer)=synchronized(gate){
        val all=read();require(all.size<MAX_PRESETS&&all.none{it.id==preset.id})
        write(all+preset)
    }
    fun remove(id:String)=synchronized(gate){write(read().filterNot{it.id==id})}
    private fun read():List<SavedHayDayTransfer>{
        if(!file.isFile)return emptyList()
        require(file.length()<=MAX_FILE)
        val root=JSONArray(file.readText(Charsets.UTF_8));require(root.length()<=MAX_PRESETS)
        return List(root.length()){i->
            val o=root.getJSONObject(i)
            val source=PortableProfileJson.decode(o.getString("source"))?:error("Invalid stored source")
            val assignments=PortableProfileJson.assignmentsDecode(o.getString("assignments"))?:error("Invalid saved assignments")
            val missing=o.getJSONArray("unresolved");require(missing.length()<=18)
            SavedHayDayTransfer(o.getString("id"),source,assignments,List(missing.length()){missing.getString(it)}.toSet())
        }
    }
    private fun write(presets:List<SavedHayDayTransfer>){
        require(presets.size<=MAX_PRESETS)
        val json=JSONArray(presets.map{p->JSONObject().put("id",p.id)
            .put("source",PortableProfileJson.encode(p.source.copy(calibration=CalibrationBook())))
            .put("assignments",PortableProfileJson.assignmentsJson(p.assignments))
            .put("unresolved",JSONArray(p.unresolvedTemplates.toList()))}).toString()
        require(json.toByteArray(Charsets.UTF_8).size<=MAX_FILE)
        val tmp=File(file.parentFile,"hayday-portable-presets-v1.tmp")
        try{tmp.writeText(json,Charsets.UTF_8);check(tmp.renameTo(file)){"Preset save failed"}}
        finally{tmp.delete()}
    }
}
object PortableHayDaySettings {
    private const val PREFS="hayday_wheat_templates_v1"
    fun snapshot(context:Context):List<WheatTemplateSet>{
        val p=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        return List(6){i->WheatTemplateSet(p.getString("${i}_READY",null),p.getString("${i}_GROWING",null),p.getString("${i}_EMPTY",null))}
    }
    // Only invoked after the user explicitly chooses an imported profile and confirms replacement.
    fun activate(context:Context,assignments:List<WheatTemplateSet>):Boolean{
        require(assignments.size==6)
        val edit=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
        assignments.forEachIndexed{i,set->HayDayWheatInspector.knownStates.forEach{s->edit.putString("${i}_${s.name}",set.idFor(s))}}
        return edit.commit()
    }
}
