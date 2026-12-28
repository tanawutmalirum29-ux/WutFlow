package com.wutflow.app

import com.wutflow.app.WutStyle.actionStyle
import com.wutflow.app.WutStyle.information
import com.wutflow.app.WutStyle.toolbar
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
/** Profile transfer is file-based. Android's picker owns the destination,
 * and sharing occurs only when the user explicitly opens the share sheet.
 */
class ProfileTransferActivity:Activity(){
    private val green=WutStyle.primary
    private val ink=WutStyle.ink
    private val subtle=WutStyle.muted
    private val cream=WutStyle.canvas
    private val white=Color.WHITE
    private val worker=Executors.newSingleThreadExecutor()
    private lateinit var capture:CaptureStore
    private lateinit var presets:HayDayTransferPresets
    private var saved:List<SavedHayDayTransfer> = emptyList()
    private var includeSamples=false
    private var titleText=""
    private var titleField:EditText?=null
    private var exportUri:Uri?=null
    private var staged:ProfileTransferZip.Archive?=null
    private var stagedInfo:CaptureTransferDescription?=null
    private var busy=false
    private var status=""
    private var statusView:TextView?=null
    private var scroll:ScrollView?=null
    private var thai=true
    private fun tr(th:String,en:String)=if(thai)th else en
    private fun dp(n:Int)=(n*resources.displayMetrics.density+.5f).toInt()
    override fun onCreate(savedState:Bundle?){
        super.onCreate(savedState)
        thai=intent.getBooleanExtra("thai",true)
        titleText=tr("โปรไฟล์ Hay Day","Hay Day profile")
        capture=CaptureStore(applicationContext)
        presets=HayDayTransferPresets(applicationContext)
        savedState?.let{
            includeSamples=it.getBoolean("samples")
            titleText=it.getString("titleText",titleText);exportUri=it.getString("uri")?.let(Uri::parse)
        }
        refresh();render(false)
    }
    override fun onSaveInstanceState(out:Bundle){
        syncTitle()
        out.putBoolean("samples",includeSamples)
        out.putString("titleText",titleText);out.putString("uri",exportUri?.toString())
        super.onSaveInstanceState(out)
    }
    override fun onDestroy(){worker.shutdown();super.onDestroy()}
    private fun refresh(){
        runCatching{presets.load()}.onSuccess{saved=it}.onFailure{status=tr("โหลดโปรไฟล์นำเข้าไม่สำเร็จ","Imported profile library unavailable")}
    }
    private fun syncTitle(){titleField?.let{titleText=it.text.toString().trim()}}
    private fun shape(c:Int,r:Int=12)=GradientDrawable().apply{setColor(c);cornerRadius=dp(r).toFloat()}
    private fun col()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun label(s:String,size:Float=14f,c:Int=ink,bold:Boolean=false)=TextView(this).apply{
        text=s;textSize=size;setTextColor(c);if(bold)setTypeface(typeface,Typeface.BOLD);setLineSpacing(dp(2).toFloat(),1f)
    }
    private fun LinearLayout.block(v:View,gap:Int=6){addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(gap)})}
    private fun LinearLayout.cell(v:View,last:Boolean=false){addView(v,LinearLayout.LayoutParams(0,-2,1f).apply{if(!last)marginEnd=dp(6)})}
    private fun button(s:String,primary:Boolean=false,enabled:Boolean=true,action:()->Unit)=Button(this).apply{
        text = s
        actionStyle(primary)
        textSize = 13f
        isEnabled = enabled
        setOnClickListener{action()}
    }
    private fun check(s:String,value:Boolean,enabled:Boolean=true,change:(Boolean)->Unit)=CheckBox(this).apply{
        text=s;textSize=13f;isChecked=value;isEnabled=enabled;minimumHeight=dp(48);setTextColor(ink);setOnCheckedChangeListener{_,v->change(v)}
    }
    private fun controls(p:LinearLayout,vararg v:View){val r=row();v.forEachIndexed{i,b->r.cell(b,i==v.lastIndex)};p.block(r)}
    private fun card(p:LinearLayout,title:String,body:LinearLayout.()->Unit){
        val c=col().apply{background=shape(white,18);setPadding(dp(12),dp(12),dp(12),dp(12));block(label(title,18f,green,true));body()};p.block(c,10)
    }
    private fun notice(s:String){status=s;statusView?.text=s}
    private fun render(keep:Boolean=true){
        syncTitle();val y=if(keep)scroll?.scrollY?:0 else 0
        val root=col().apply{
            setBackgroundColor(cream)
            setOnApplyWindowInsetsListener{v,i->
                if(Build.VERSION.SDK_INT>=30){val b=i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout());v.setPadding(b.left,b.top,b.right,b.bottom)}
                else {@Suppress("DEPRECATION") v.setPadding(i.systemWindowInsetLeft,i.systemWindowInsetTop,i.systemWindowInsetRight,i.systemWindowInsetBottom)}
                i
            }
        }
        val header = toolbar(tr("แชร์ / นำเข้าโปรไฟล์","Share / import profiles"), tr("ย้อนกลับ","Back"),
            tr("ไฟล์ออฟไลน์ · ไม่ใช้เซิร์ฟเวอร์","Offline file transfer · no server"), enabled = !busy)
        root.block(header,0)
        val frame=ScrollView(this).apply{isFillViewport=true};scroll=frame
        val content=col().apply{setPadding(dp(12),dp(9),dp(12),dp(16))}
        card(content,tr("ส่งออกเป็นไฟล์","Export profile file")){
            val edit=EditText(this@ProfileTransferActivity).apply{setText(titleText);setSingleLine(true);isEnabled=!busy;
                filters=arrayOf(android.text.InputFilter.LengthFilter(64));hint=tr("ชื่อโปรไฟล์","Profile name")}
            titleField=edit;block(edit)
            block(label(tr("เทมเพลตวิเคราะห์ภาพ Hay Day","Hay Day image templates"),14f,green,true))
            block(label(tr("ไฟล์ภาพเป็นตัวเลือก ปิดไว้เริ่มต้น ตรวจว่าไม่มีข้อมูลส่วนตัวในภาพก่อนแชร์","Images are optional and off by default. Check them for personal information before sharing."),13f,subtle))
            block(check(tr("รวมภาพตัวอย่างครอปของเทมเพลตที่กำหนดเท่านั้น","Include assigned template crops only"),includeSamples,!busy){includeSamples=it},0)
            block(button(tr("สร้างไฟล์ .wutflow.zip","Create .wutflow.zip"),true,!busy){chooseDestination()})
            if(exportUri!=null)block(button(tr("เปิดเมนูแชร์ไฟล์ที่สร้างแล้ว","Share the saved file"),enabled=!busy){shareSaved()},0)
        }
        card(content,tr("นำเข้าไฟล์จากอีกเครื่อง","Import from another phone")){
            block(label(tr("นำเข้าเทมเพลตเป็นสำเนาใหม่ ตรวจไฟล์ก่อนบันทึก","Templates are verified and imported as a new copy."),13f))
            block(button(tr("เลือกไฟล์โปรไฟล์","Choose profile archive"),true,!busy){chooseImport()})
            staged?.let{a->
                val info=stagedInfo ?: return@let
                block(label(a.profile.name,17f,green,true))
                block(label(tr("เทมเพลตพร้อมภาพ ","Templates with samples ")+info.templateIds.size))
                controls(this,button(tr("ยกเลิก","Discard"),enabled=!busy){staged=null;stagedInfo=null;render()},
                    button(tr("นำเข้าเป็นสำเนา","Import new copy"),true,!busy){importStaged()})
            }
        }
        card(content,tr("โปรไฟล์ Hay Day ที่นำเข้า","Imported Hay Day presets")){
            if(saved.isEmpty())block(label(tr("ยังไม่มีโปรไฟล์นำเข้า","No imported presets"),13f,subtle))
            saved.forEach{p->
                val ready=p.assignments.sumOf{set->HayDayWheatInspector.knownStates.count{set.idFor(it)!=null}}
                block(label(p.source.name,16f,green,true))
                block(label(tr("การกำหนดพร้อมใช้ ","Resolved assignments ")+ready+"/18 · "+
                    tr("เทมเพลตที่ต้องหาใหม่ ","Unresolved templates ")+p.unresolvedTemplates.size,13f,subtle))
                controls(this,button(tr("เปิดใช้การกำหนด","Activate assignments"),true,!busy&&ready>0){confirmActivation(p)},
                    button(tr("ลบรายการ","Remove preset"),enabled=!busy){removePreset(p)})
                if(p.unresolvedTemplates.isNotEmpty()){
                    val labels=p.source.bindings.associate{it.id to (it.profile+" / "+it.name)}
                    block(label(p.unresolvedTemplates.joinToString(", "){labels[it]?:it},12f,subtle))
                }
                if(ready==0)block(label(tr("ไฟล์นี้มีแต่การตั้งค่าเดิม ต้องนำภาพตัวอย่างมาด้วยหรือกำหนดเทมเพลตใหม่ใน Hay Day","Settings are retained, but no local template samples are resolved. Import samples or configure templates again."),12f,subtle))
            }
            block(label(tr("เปิดใช้โปรไฟล์จะเปลี่ยนการกำหนดเทมเพลต Hay Day ปัจจุบันเท่านั้น ไม่ลบไฟล์ภาพ","Activation replaces only current Hay Day assignments after confirmation, not captures."),12f,subtle),0)
        }
        card(content,tr("สถานะ","Status")){
            statusView=label(status.ifBlank{tr("พร้อม — ไม่ส่งไฟล์ไปที่ใดจนกว่าจะเลือกแชร์ด้วยตัวเอง","Ready — no file is sent until you choose a share destination")},13f,green,true);block(statusView!!,0)
        }
        frame.addView(content,android.widget.FrameLayout.LayoutParams(-1,-2));root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root);root.requestApplyInsets();frame.post{frame.scrollTo(0,y)}
    }
    private fun chooseDestination(){
        syncTitle()
        if(titleText.isBlank()||titleText.length>64){
            notice(tr("ใส่ชื่อ","Enter a name and select some data"));return
        }
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
            addCategory(Intent.CATEGORY_OPENABLE);type="application/zip";putExtra(Intent.EXTRA_TITLE,"WutFlow-profile.wutflow.zip")
        }
        startActivityForResult(intent,EXPORT)
    }
    private fun chooseImport(){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type="*/*"},IMPORT)}
    @Deprecated("Storage Access Framework result, no broad filesystem permission")
    override fun onActivityResult(request:Int,result:Int,data:Intent?){
        super.onActivityResult(request,result,data)
        if(result!=RESULT_OK)return
        val uri=data?.data?:return
        when(request){EXPORT->export(uri);IMPORT->readImport(uri)}
    }
    private fun done(message:String){
        runOnUiThread{if(!isDestroyed){busy=false;status=message;refresh();render()}}
    }
    private fun export(uri:Uri){
        syncTitle()
        val name=titleText
        val crops=includeSamples
        busy=true;status=tr("กำลังสร้างไฟล์","Building archive");render()
        worker.execute{
            val temp=File(cacheDir,"wutflow-transfer-${UUID.randomUUID()}.zip")
            try{
                val wheat=PortableHayDaySettings.snapshot(applicationContext)
                val all=capture.templates();val ids=wheat.orEmpty().flatMap{s->HayDayWheatInspector.knownStates.mapNotNull{s.idFor(it)}}.toSet()
                val binding=all.filter{it.id in ids}.map{PortableBinding(it.id,it.name,it.profile,it.threshold,it.roi)}
                val profile=PortableProfile(name,CalibrationBook(),wheat,binding)
                require(PortableProfileJson.valid(profile))
                val requestedTemplates=if(crops)binding.map{it.id}.toSet()else emptySet()
                val assets=capture.exportTransfer(requestedTemplates,emptySet())
                temp.outputStream().use{ProfileTransferZip.write(it,ProfileTransferZip.Archive(profile,assets))}
                // Only copy a complete archive that passed a full verification.
                temp.inputStream().use{ProfileTransferZip.read(it)}
                contentResolver.openOutputStream(uri,"w")?.use{out->temp.inputStream().use{it.copyTo(out)}}?:error("Cannot write selected file")
                val sizeKb=temp.length()/1024
                runOnUiThread{if(!isDestroyed){
                    exportUri=uri;busy=false
                    val missing=(if(crops)ids-requestedTemplates else emptySet()).size
                    status=tr("สร้างไฟล์แล้ว ","Saved file ")+sizeKb+" KB"+
                        if(missing>0)tr(" · มีข้อมูลอ้างอิงที่หาไม่พบ "," · Missing requested assets ")+missing else ""
                    render()
                }}
            }catch(_:Exception){
                done(tr("ส่งออกไม่สำเร็จ ตรวจชื่อโปรไฟล์/ขนาดไฟล์รวมไม่เกิน 16 MiB และให้เทมเพลตอยู่ในโปรไฟล์เดียวกัน หากไฟล์ปลายทางไม่ครบให้ลบไฟล์นั้น","Export failed. Check profile name, size and that chosen templates share one source profile. Remove any incomplete destination file."))
            }finally{temp.delete()}
        }
    }
    private fun shareSaved(){
        val uri=exportUri?:return
        val intent=Intent(Intent.ACTION_SEND).apply{
            type="application/zip";putExtra(Intent.EXTRA_STREAM,uri)
            clipData=ClipData.newUri(contentResolver,"WutFlow profile",uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching{startActivity(Intent.createChooser(intent,tr("แชร์ไฟล์ WutFlow","Share WutFlow file")))}
            .onFailure{notice(tr("เปิดเมนูแชร์ไม่ได้ — สร้างไฟล์ใหม่หรือแชร์จากตัวจัดการไฟล์","Unable to share. Export again or use your file manager."))}
    }
    private fun readImport(uri:Uri){
        staged=null;stagedInfo=null;busy=true;status=tr("กำลังตรวจไฟล์และภาพ","Validating archive and images");render()
        worker.execute{
            try{
                val source=contentResolver.openInputStream(uri)?.use{ProfileTransferZip.read(it)}?:error("Cannot open file")
                if (source.profile.wheat == null) {
                    done(tr("ไม่พบโปรไฟล์ภาพ Hay Day ในไฟล์นี้","No Hay Day image profile in this archive."))
                    return@execute
                }
                // Older mixed archives can supply their image templates only.
                val templates = CaptureTransferCodec.parse(source.assets).templates
                val assets = CaptureTransferCodec.encode(templates, source.assets.entries.filterKeys { it.startsWith("templates/") })
                val archive = ProfileTransferZip.Archive(source.profile.copy(calibration=CalibrationBook()), assets)
                val info=CaptureTransferCodec.describe(archive.assets)
                runOnUiThread{if(!isDestroyed){staged=archive;stagedInfo=info;busy=false;status=tr("ไฟล์ผ่านการตรวจ เลือกนำเข้าเป็นสำเนาได้","Archive validated. Choose Import new copy.");render()}}
            }catch(_:Exception){done(tr("ไฟล์ไม่ถูกต้อง เสียหาย หรือเกินขีดจำกัด — ไม่มีการแก้ข้อมูลเดิม","Invalid, corrupt or oversized archive — existing data unchanged"))}
        }
    }
    private fun importStaged(){
        val archive=staged?:return
        busy=true;status=tr("กำลังนำเข้าเป็นสำเนา","Importing new copy");render()
        worker.execute{
            try{
                require(presets.load().size<HayDayTransferPresets.MAX_PRESETS)
                var remapped:TransferRemap?=null
                capture.importTransfer(archive.assets){ids->
                    val copy=PortableProfileImport.remap(archive.profile,ids)
                    val sets = requireNotNull(copy.mappedWheat)
                    presets.add(SavedHayDayTransfer(UUID.randomUUID().toString(),archive.profile,sets,copy.unresolvedTemplates))
                    remapped=copy
                }
                val imported=remapped?:error("Import did not commit")
                runOnUiThread{if(!isDestroyed){
                    staged=null;stagedInfo=null;busy=false
                    status=tr("นำเข้าสำเร็จ • เทมเพลตที่ต้องตั้งใหม่ ","Imported • unresolved templates ") +
                        imported.unresolvedTemplates.size + tr(" • เปิดใช้จากคลังด้านล่าง"," • activate a preset below")
                    refresh();render()
                }}
            }catch(_:Throwable){done(tr("นำเข้าไม่สำเร็จ: ขีดจำกัดคลังหรือข้อมูลไม่ถูกต้อง โปรดตรวจคลังก่อนลองใหม่","Import failed: library limits or invalid data. Check your libraries before retrying."))}
        }
    }
    private fun confirmActivation(p:SavedHayDayTransfer){
        AlertDialog.Builder(this).setTitle(tr("ใช้การกำหนดนี้แทน Hay Day ปัจจุบัน?","Replace current Hay Day assignments?"))
            .setMessage(tr("เทมเพลตที่ไม่รวมภาพตัวอย่างจะยังไม่ถูกกำหนด คุณต้องตั้งใหม่เอง การตั้งค่าปัจจุบันถูกแทนที่เมื่อยืนยันเท่านั้น","Templates without included samples remain unassigned and must be configured again. Current assignments change only if you confirm."))
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->
                busy=true;render();worker.execute{
                    val result=runCatching{
                        val ids=capture.templates().map{it.id}.toSet()
                        val safe=p.assignments.map{s->WheatTemplateSet(s.ready?.takeIf{it in ids},s.growing?.takeIf{it in ids},s.empty?.takeIf{it in ids})}
                        require(safe.any{s->HayDayWheatInspector.knownStates.any{s.idFor(it)!=null}}){"Imported templates no longer exist"}
                        PortableHayDaySettings.activate(applicationContext,safe)
                    }.getOrDefault(false)
                    done(if(result)tr("เปิดใช้แล้ว เปิดหน้า Hay Day เพื่อตรวจเทมเพลต","Activated. Open Hay Day to check the templates.")else tr("เปิดใช้ไม่สำเร็จ — ตรวจเทมเพลต","Activation failed — check template availability"))
                }
            }.show()
    }
    private fun removePreset(p:SavedHayDayTransfer){
        AlertDialog.Builder(this).setTitle(tr("ลบโปรไฟล์นำเข้านี้?","Remove this imported preset?"))
            .setMessage(tr("เทมเพลตและภาพจะยังอยู่ในเครื่อง","Your templates and images will be kept."))
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->
                busy=true;render();worker.execute{val ok=runCatching{presets.remove(p.id)}.isSuccess;done(if(ok)tr("ลบรายการแล้ว","Preset removed")else tr("ลบไม่สำเร็จ","Removal failed"))}
            }.show()
    }
    companion object{private const val EXPORT=9201;private const val IMPORT=9202}
}
