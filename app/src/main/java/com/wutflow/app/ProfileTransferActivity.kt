package com.wutflow.app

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
    private val green=Color.rgb(30,121,83)
    private val ink=Color.rgb(16,38,33)
    private val subtle=Color.rgb(78,106,94)
    private val cream=Color.rgb(241,246,242)
    private val pale=Color.rgb(216,238,226)
    private val white=Color.WHITE
    private val worker=Executors.newSingleThreadExecutor()
    private lateinit var capture:CaptureStore
    private lateinit var calibration:CalibrationStore
    private lateinit var presets:HayDayTransferPresets
    private var book=CalibrationBook()
    private var saved:List<SavedHayDayTransfer> = emptyList()
    private var selected=emptySet<String>()
    private var includeWheat=true
    private var includeSamples=false
    private var includeReferences=false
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
        calibration=CalibrationStore(applicationContext)
        presets=HayDayTransferPresets(applicationContext)
        savedState?.let{
            selected=it.getStringArrayList("selected")?.toSet()?:emptySet()
            includeWheat=it.getBoolean("wheat",true);includeSamples=it.getBoolean("samples");includeReferences=it.getBoolean("references")
            titleText=it.getString("titleText",titleText);exportUri=it.getString("uri")?.let(Uri::parse)
        }
        refresh();render(false)
    }
    override fun onSaveInstanceState(out:Bundle){
        syncTitle();out.putStringArrayList("selected",ArrayList(selected))
        out.putBoolean("wheat",includeWheat);out.putBoolean("samples",includeSamples);out.putBoolean("references",includeReferences)
        out.putString("titleText",titleText);out.putString("uri",exportUri?.toString())
        super.onSaveInstanceState(out)
    }
    override fun onDestroy(){worker.shutdown();super.onDestroy()}
    private fun refresh(){
        runCatching{calibration.load()}.onSuccess{book=it;selected=selected.intersect(book.viewports.map{v->v.id}.toSet())}
            .onFailure{status=tr("โหลดคลังสอบเทียบไม่สำเร็จ — ไม่แก้ข้อมูลเดิม","Calibration library unavailable; existing data untouched")}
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
        text=s;isAllCaps=false;minHeight=dp(48);minimumHeight=dp(48);minWidth=0;minimumWidth=0;textSize=13f
        setPadding(dp(7),dp(8),dp(7),dp(8));background=shape(if(primary)green else pale,9)
        setTextColor(if(primary)white else ink);isEnabled=enabled;alpha=if(enabled)1f else .45f;setOnClickListener{action()}
    }
    private fun check(s:String,value:Boolean,enabled:Boolean=true,change:(Boolean)->Unit)=CheckBox(this).apply{
        text=s;textSize=13f;isChecked=value;isEnabled=enabled;minimumHeight=dp(48);setTextColor(ink);setOnCheckedChangeListener{_,v->change(v)}
    }
    private fun controls(p:LinearLayout,vararg v:View){val r=row();v.forEachIndexed{i,b->r.cell(b,i==v.lastIndex)};p.block(r)}
    private fun card(p:LinearLayout,title:String,body:LinearLayout.()->Unit){
        val c=col().apply{background=shape(white);setPadding(dp(12),dp(12),dp(12),dp(12));block(label(title,18f,green,true));body()};p.block(c,10)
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
        val header=col().apply{setBackgroundColor(ink);setPadding(dp(14),dp(11),dp(14),dp(11))
            block(label(tr("แชร์ / นำเข้าโปรไฟล์","Share / import profiles"),23f,white,true))
            block(label(tr("ไฟล์ออฟไลน์ · ไม่ใช้เซิร์ฟเวอร์","Offline file transfer · no server"),12f,white))
            block(button(tr("ย้อนกลับ","Back"),enabled=!busy){finish()},0)}
        root.block(header,0)
        val frame=ScrollView(this).apply{isFillViewport=true};scroll=frame
        val content=col().apply{setPadding(dp(12),dp(9),dp(12),dp(16))}
        card(content,tr("ส่งออกเป็นไฟล์","Export profile file")){
            val edit=EditText(this@ProfileTransferActivity).apply{setText(titleText);setSingleLine(true);isEnabled=!busy;
                filters=arrayOf(android.text.InputFilter.LengthFilter(64));hint=tr("ชื่อโปรไฟล์","Profile name")}
            titleField=edit;block(edit)
            block(check(tr("การกำหนดเทมเพลต Hay Day 6 แปลง","Hay Day six-plot template assignments"),includeWheat,!busy){includeWheat=it;if(!it)includeSamples=false;render()})
            block(label(tr("เลือกมุมมอง/กลุ่มสอบเทียบที่จะส่ง","Choose calibrated viewports/groups to include"),14f,green,true))
            if(book.viewports.isEmpty())block(label(tr("ยังไม่มีข้อมูลสอบเทียบ","No saved calibrations"),13f,subtle))
            book.viewports.forEach{v->
                block(check(v.name+" · ${v.width}×${v.height} · ${v.groups.size} "+tr("กลุ่ม","groups"),v.id in selected,!busy){
                    selected=if(it)selected+v.id else selected-v.id
                },0)
            }
            if(book.viewports.isNotEmpty())controls(this,button(tr("เลือกทั้งหมด","Select all"),enabled=!busy){selected=book.viewports.map{it.id}.toSet();render()},
                button(tr("ไม่เลือก","Clear"),enabled=!busy){selected=emptySet();render()})
            block(label(tr("ไฟล์ภาพเป็นตัวเลือก ปิดไว้เริ่มต้น ตรวจว่าไม่มีข้อมูลส่วนตัวในภาพก่อนแชร์","Images are optional and off by default. Check them for personal information before sharing."),13f,subtle))
            block(check(tr("รวมภาพตัวอย่างครอปของเทมเพลตที่กำหนดเท่านั้น","Include assigned template crops only"),includeSamples,!busy&&includeWheat){includeSamples=it},0)
            block(check(tr("รวม PNG อ้างอิงเฉพาะมุมมองที่เลือก (สูงสุด 8 ภาพ)","Include selected PNG references (max 8)"),includeReferences,!busy){includeReferences=it},0)
            block(button(tr("สร้างไฟล์ .wutflow.zip","Create .wutflow.zip"),true,!busy){chooseDestination()})
            if(exportUri!=null)block(button(tr("เปิดเมนูแชร์ไฟล์ที่สร้างแล้ว","Share the saved file"),enabled=!busy){shareSaved()},0)
        }
        card(content,tr("นำเข้าไฟล์จากอีกเครื่อง","Import from another phone")){
            block(label(tr("นำเข้าเป็นสำเนาใหม่ ไม่เขียนทับกลุ่ม/โปรไฟล์เดิม ข้อมูลภาพจะถูกตรวจสอบก่อนบันทึก","Import as a new copy. Existing calibrations/profiles remain untouched; image payloads are validated before saving."),13f))
            block(button(tr("เลือกไฟล์โปรไฟล์","Choose profile archive"),true,!busy){chooseImport()})
            staged?.let{a->
                val info=stagedInfo ?: return@let
                block(label(a.profile.name,17f,green,true))
                block(label(tr("มุมมอง ","Viewports ")+a.profile.calibration.viewports.size+" · "+
                    tr("เทมเพลตพร้อมภาพ ","Templates with samples ")+info.templateIds.size+" · "+
                    tr("ภาพอ้างอิง ","Reference images ")+info.referenceIds.size))
                val dims=deviceDimensions()
                block(label(tr("ขนาดหน้าต่างเครื่องนี้ ","This window ")+dims.first+"×"+dims.second,13f,subtle))
                a.profile.calibration.viewports.forEach{v->
                    val same=PortableProfileImport.dimensionsMatch(v,dims.first,dims.second)
                    block(label(v.name+" · ${v.width}×${v.height} · "+PortableProfileImport.orientation(v.width,v.height)+
                        if(same)tr(" · ขนาดตรง แต่ต้องตรวจซูม"," · Size matches; verify zoom")else tr(" · ขนาดไม่ตรง ต้องสอบเทียบใหม่"," · Different size; recalibration required"),12f,subtle))
                }
                block(label(tr("พิกัดและเส้นทางเก็บตามภาพเดิมเท่านั้น ไม่ปรับใช้กับหน้าจอ/ซูมใหม่อัตโนมัติ ต้องตรวจด้วยภาพใหม่ก่อนเสมอ","Coordinates and paths remain tied to the original image. Never apply them automatically to a new display/zoom; recalibrate from a new capture."),13f,green,true))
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
            block(label(tr("เปิดใช้โปรไฟล์จะเปลี่ยนการกำหนดเทมเพลต Hay Day ปัจจุบันเท่านั้น ไม่ลบไฟล์ภาพหรือกลุ่มสอบเทียบ","Activation replaces only current Hay Day assignments after confirmation, not captures or calibrated groups."),12f,subtle),0)
        }
        card(content,tr("สถานะ","Status")){
            statusView=label(status.ifBlank{tr("พร้อม — ไม่ส่งไฟล์ไปที่ใดจนกว่าจะเลือกแชร์ด้วยตัวเอง","Ready — no file is sent until you choose a share destination")},13f,green,true);block(statusView!!,0)
        }
        frame.addView(content,android.widget.FrameLayout.LayoutParams(-1,-2));root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root);root.requestApplyInsets();frame.post{frame.scrollTo(0,y)}
    }
    private fun deviceDimensions():Pair<Int,Int>{
        return if(Build.VERSION.SDK_INT>=30){val b=windowManager.currentWindowMetrics.bounds;b.width() to b.height()}
        else{@Suppress("DEPRECATION") val d=android.util.DisplayMetrics().also{windowManager.defaultDisplay.getRealMetrics(it)};d.widthPixels to d.heightPixels}
    }
    private fun chooseDestination(){
        syncTitle()
        if(titleText.isBlank()||titleText.length>64||(!includeWheat&&selected.isEmpty())){
            notice(tr("ใส่ชื่อและเลือกข้อมูลอย่างน้อยหนึ่งรายการ","Enter a name and select some data"));return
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
        val name=titleText;val chosen=selected.toSet();val wheatFlag=includeWheat;val crops=includeSamples&&wheatFlag;val references=includeReferences
        busy=true;status=tr("กำลังสร้างไฟล์","Building archive");render()
        worker.execute{
            val temp=File(cacheDir,"wutflow-transfer-${UUID.randomUUID()}.zip")
            try{
                val selectedBook=CalibrationBook(calibration.load().viewports.filter{it.id in chosen})
                require(selectedBook.viewports.size==chosen.size){"Selected viewport no longer exists"}
                val wheat=if(wheatFlag)PortableHayDaySettings.snapshot(applicationContext)else null
                val all=capture.templates();val ids=wheat.orEmpty().flatMap{s->HayDayWheatInspector.knownStates.mapNotNull{s.idFor(it)}}.toSet()
                val binding=all.filter{it.id in ids}.map{PortableBinding(it.id,it.name,it.profile,it.threshold,it.roi)}
                val profile=PortableProfile(name,selectedBook,wheat,binding)
                require(PortableProfileJson.valid(profile))
                val requestedTemplates=if(crops)binding.map{it.id}.toSet()else emptySet()
                val currentImages=capture.captureFiles().map{it.name}.toSet()
                val requestedRefs=if(references)profile.referencedImages().intersect(currentImages)else emptySet()
                val assets=capture.exportTransfer(requestedTemplates,requestedRefs)
                temp.outputStream().use{ProfileTransferZip.write(it,ProfileTransferZip.Archive(profile,assets))}
                // Only copy a complete archive that passed a full verification.
                temp.inputStream().use{ProfileTransferZip.read(it)}
                contentResolver.openOutputStream(uri,"w")?.use{out->temp.inputStream().use{it.copyTo(out)}}?:error("Cannot write selected file")
                val sizeKb=temp.length()/1024
                runOnUiThread{if(!isDestroyed){
                    exportUri=uri;busy=false
                    val missing=(if(crops)ids-requestedTemplates else emptySet()).size+(if(references)profile.referencedImages()-requestedRefs else emptySet()).size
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
                val archive=contentResolver.openInputStream(uri)?.use{ProfileTransferZip.read(it)}?:error("Cannot open file")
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
                // Capacity check before publishing assets; recheck under the calibration store's atomic update.
                val current=calibration.load()
                require(current.viewports.size+archive.profile.calibration.viewports.size<=CalibrationValidation.MAX_VIEWPORTS)
                if(archive.profile.wheat!=null)require(presets.load().size<HayDayTransferPresets.MAX_PRESETS)
                var remapped:TransferRemap?=null
                capture.importTransfer(archive.assets){ids->
                    val copy=PortableProfileImport.remap(archive.profile,ids)
                    val newIds=copy.copied.viewports.map{it.id}.toSet()
                    var calibrationAdded=false
                    try{
                        if(newIds.isNotEmpty()){
                            calibration.update{existing->existing.copy(viewports=existing.viewports+copy.copied.viewports)}
                            calibrationAdded=true
                        }
                        copy.mappedWheat?.let{sets->
                            presets.add(SavedHayDayTransfer(UUID.randomUUID().toString(),archive.profile.copy(calibration=CalibrationBook()),sets,copy.unresolvedTemplates))
                        }
                        remapped=copy
                    }catch(failure:Throwable){
                        // Only remove IDs added by this import. Existing/live overlay groups are preserved.
                        if(calibrationAdded)calibration.update{b->b.copy(viewports=b.viewports.filter{it.id !in newIds})}
                        throw failure
                    }
                }
                val imported=remapped?:error("Import did not commit")
                runOnUiThread{if(!isDestroyed){
                    staged=null;stagedInfo=null;busy=false
                    status=tr("นำเข้าสำเร็จ ","Imported ")+imported.copied.viewports.size+tr(" มุมมอง · ขาดเทมเพลต "," viewports · unresolved templates ")+
                        imported.unresolvedTemplates.size+tr(" · ภาพที่ต้องผูกใหม่ "," · references to reattach ")+imported.unresolvedReferences.size+
                        tr(" · เปิดใช้ Hay Day จากคลังด้านล่าง"," · activate Hay Day preset below")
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
                    done(if(result)tr("เปิดใช้แล้ว เปิดหน้า Hay Day เพื่อตรวจและสอบเทียบใหม่","Activated. Open Hay Day to inspect and recalibrate.")else tr("เปิดใช้ไม่สำเร็จ — ตรวจเทมเพลต","Activation failed — check template availability"))
                }
            }.show()
    }
    private fun removePreset(p:SavedHayDayTransfer){
        AlertDialog.Builder(this).setTitle(tr("ลบโปรไฟล์นำเข้านี้?","Remove this imported preset?"))
            .setMessage(tr("ไม่ลบเทมเพลต ภาพ หรือข้อมูลสอบเทียบ","Templates, images and calibrations will not be deleted"))
            .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok){_,_->
                busy=true;render();worker.execute{val ok=runCatching{presets.remove(p.id)}.isSuccess;done(if(ok)tr("ลบรายการแล้ว","Preset removed")else tr("ลบไม่สำเร็จ","Removal failed"))}
            }.show()
    }
    companion object{private const val EXPORT=9201;private const val IMPORT=9202}
}
