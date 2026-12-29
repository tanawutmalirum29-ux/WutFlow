package com.wutflow.app

import com.wutflow.app.WutStyle.actionStyle
import com.wutflow.app.WutStyle.information
import com.wutflow.app.WutStyle.styleButton
import com.wutflow.app.WutStyle.toolbar

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VisionMemoryActivity : Activity() {
    private val settings by lazy { getSharedPreferences("MainActivity",MODE_PRIVATE) }
    private val thai by lazy { settings.getBoolean("thai",true) }
    private val developer by lazy { BuildConfig.DEBUG || settings.getBoolean(FloatingOverlayService.DEBUG_MODE,false) }
    private fun tr(th: String,en: String) = if (thai) th else en
    private val selected = mutableSetOf<Long>()
    private var version: String? = null
    private var proposed: String? = null
    private var page = 0
    private var manage = false
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var busy = false
    private val green = WutStyle.primary
    private val ink = WutStyle.ink
    private fun dp(n: Int) = (resources.displayMetrics.density*n).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Float=15f) = TextView(this).apply {
        text = value; textSize = size; setTextColor(ink); setPadding(0,dp(7),0,dp(7))
        body.addView(this)
    }
    private fun button(value: String, primary: Boolean=false, danger: Boolean=false, action: ()->Unit) {
        body.addView(Button(this).apply {
            text = value
            actionStyle(primary, danger)
            setOnClickListener { if (!busy) action() }
        },LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(5) })
    }
    private fun confirm(message: String, action: ()->Unit) {
        AlertDialog.Builder(this).setMessage(message).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok) { _,_ -> action() }.show()
    }
    private data class Page(val state: VisionState,val used: Long,val images: Map<Long,Bitmap?>,
                            val previous: String,val original: String,val message: String,
                            val suggestions:List<ScanSuggestion>,val suggestionImage:Bitmap?)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = column().apply {
            val margin = dp(maxOf(16,(resources.configuration.screenWidthDp-520)/2))
            setPadding(margin,dp(12),margin,dp(20))
        }
        setContentView(ScrollView(this).apply {
            addView(body)
            setBackgroundColor(WutStyle.canvas)
            setOnApplyWindowInsetsListener { view,insets ->
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
                insets
            }
        })
        status = label("")
        runTask()
    }

    private fun runTask(action: (Context,VisionState)->String = { _,_ -> "" }) {
        if (busy) return
        busy = true
        status.text = tr("กำลังตรวจข้อมูล…","Checking…")
        val number = page
        VisionBrain.task(this,{ app,initial ->
            val result = action(app,initial)
            val current = requireNotNull(VisionBrain.state)
            val files = current.personal.mapNotNull { it.image }
            val used = files.sumOf { it.length() } + current.reviewIndex.samples.size*DIM*4L + current.release.bytes
            val images = current.personal.drop(number*10).take(10).associate { row ->
                row.row to row.image?.let {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(it.path,opts)
                    opts.inJustDecodeBounds = false
                    opts.inSampleSize = maxOf(1,maxOf(opts.outWidth,opts.outHeight)/96)
                    BitmapFactory.decodeFile(it.path,opts)
                }
            }
            val repo = VisionReleases(app)
            val suggestions=ScanSuggestionStore(app).all()
            val suggestionImage=suggestions.firstOrNull()?.image?.let{BitmapFactory.decodeFile(it.path)}
            Page(current,used,images,repo.previous,repo.original,result,suggestions,suggestionImage)
        }) { result ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess { render(it) }.onFailure {
                    status.text = tr("ไม่สำเร็จ • ตรวจรุ่น ไฟล์ ข้อมูลซ้ำ หรือเครือข่าย แล้วลองใหม่",
                        "Failed • check version, files, duplicates or network, then retry.")
                    if (body.childCount == 1) button(tr("ลองใหม่","Retry")) { runTask() }
                    (body.parent as ScrollView).scrollTo(0,0)
                }
            }
        }
    }

    private fun render(data: Page) {
        body.removeAllViews()
        val state = data.state
        val release = state.release
        val rows = state.personal
        selected.retainAll(rows.map { it.row }.toSet())
        body.addView(toolbar(tr("ความจำ AI","AI memory"), tr("กลับ","Back")))
        button(tr("ผังมาตรฐาน / ส่งออกข้อมูลสแกน","Standard layout / export scan")) { startActivity(Intent(this,LayoutMemoryActivity::class.java)) }
        status = label(data.message.ifEmpty { tr("พร้อมใช้ออฟไลน์","Ready offline") }).information()
        label("MobileNetV3 Small Vision · AI ${release.version} · DB ${release.database}\n" +
            tr("โมเดล","Model")+" ${release.key.version} · ${release.bytes} B · ${DIM}D")
        label(tr("อัปเดต AI ได้โดยไม่ต้องติดตั้ง APK ใหม่ • รุ่นที่ใช้อยู่ ","Update AI without reinstalling APK • active ")+release.version,14f)
        button(tr("ตรวจอัปเดต AI","Check AI update"),primary=true) {
            runTask { app,s ->
                version = VisionReleases(app).latest()
                if (VisionReleases.newer(requireNotNull(version),s.release.version))
                    tr("พบ AI รุ่นใหม่ ","New AI available ")+version else tr("AI เป็นรุ่นล่าสุดแล้ว","AI is up to date")
            }
        }
        version?.takeIf { VisionReleases.newer(it,release.version) }?.let { next ->
            label(tr("พร้อมดาวน์โหลด AI ","AI ready to download ")+next)
            button(tr("ดาวน์โหลดและติดตั้ง AI ","Download and install AI ")+next,primary=true) { switch(next,true) }
        }
        if(release.version!=data.previous)
            button(tr("ย้อนกลับ AI รุ่น ","Rollback AI to ")+data.previous) { switch(data.previous) }
        label(tr("เรียนรู้แล้ว","Learned types")+" ${state.reviewIndex.labels.size} · "+
            tr("ภาพส่วนตัว","Photos")+" ${rows.count { it.image != null }}\n"+
            tr("เวกเตอร์ส่วนกลาง","Global vectors")+" ${release.global.samples.size} · "+
            tr("ส่วนตัว","Personal")+" ${rows.size} · ~${data.used/1024} KiB")
        if (state.reviewIndex.samples.isEmpty()) label(tr("ยังไม่มีตัวอย่าง เลือกรูปภาพแล้วตรวจชื่อวัตถุก่อนบันทึก",
            "Choose a photo, then review the object name before saving."))
        val tray=ScanSuggestionStore(this)
        label(tr("ความจำจากการสแกน","Learning from scans"),18f)
        label(tr("เก็บเฉพาะภาพตัดที่ AI พบซ้ำและเทียบผังได้ในเครื่อง เพื่อให้ตรวจชื่อก่อนนำเข้า • ไม่ส่งคำทายขึ้นคลัง",
            "Keep small repeated, mapped crop suggestions locally for review. Guesses are never uploaded."),13f)
        button(if(tray.enabled())tr("หยุดเก็บตัวอย่างเสนอแนะ","Stop collecting suggestions")
            else tr("เปิดเก็บตัวอย่างเสนอแนะ","Collect scan suggestions"),primary=tray.enabled()){
            runTask { app,_ -> val store=ScanSuggestionStore(app);store.setEnabled(!store.enabled());tr("บันทึกการตั้งค่าแล้ว","Preference saved") }
        }
        label(tr("รอตรวจชื่อ","Awaiting label review")+" ${data.suggestions.size}/24")
        data.suggestions.firstOrNull()?.let{suggestion->
            body.addView(ImageView(this).apply {
                setImageBitmap(data.suggestionImage);adjustViewBounds=true;maxHeight=dp(180)
                contentDescription=tr("ภาพตัดที่ AI เสนอ","Suggested object crop")
            })
            label(tr("AI ทาย: ","AI guessed: ")+suggestion.label.name(thai)+" · %.2f".format(suggestion.score))
            val sharing=ReviewInbox(this).enabled()
            label(if(sharing)tr("เมื่อยืนยัน ชื่อนี้และภาพตัดจะเข้าคิวส่งคลังส่วนตัว","After confirmation, this cropped item enters the private sync queue")
                else tr("เมื่อยืนยัน จะเก็บความรู้ในเครื่องเท่านั้น","On confirmation, saved locally only"),13f)
            fun saveSuggestion(name:Identity){
                runTask { app,current->
                    val crop=suggestion.image.inputStream().use(::readObject)
                    FarmStore(app).use{VisionStore(it).teachPhoto(app.filesDir,crop,name,current.release,reviewed=true)}
                    ScanSuggestionStore(app).remove(suggestion.key)
                    VisionBrain.load(app)
                    tr("ยืนยันตัวอย่างแล้ว","Confirmed example saved")
                }
            }
            button(tr("ใช่ • บันทึกความจำ","Correct • save learning"),primary=true){saveSuggestion(suggestion.label)}
            button(tr("แก้ชื่อก่อนบันทึก","Correct label before saving")){
                val known=state.reviewLive.labels.filter{it.state!="preview"}.distinctBy{it.id to it.state}.sortedBy{it.name(thai)}
                AlertDialog.Builder(this).setTitle(tr("เลือกชื่อที่ถูกต้อง","Choose correct label"))
                    .setItems(known.map{it.name(thai)}.toTypedArray()){_,index->saveSuggestion(known[index])}
                    .setNegativeButton(android.R.string.cancel,null).show()
            }
            button(tr("ทิ้งตัวอย่างนี้","Discard suggestion"),danger=true){
                runTask {app,_->ScanSuggestionStore(app).remove(suggestion.key);tr("ทิ้งแล้ว • ไม่ส่งคลัง","Discarded; not sent")}
            }
            button(tr("ล้างข้อเสนอทั้งหมด","Clear all suggestions"),danger=true){
                confirm(tr("ลบเฉพาะข้อเสนอที่ยังไม่ยืนยัน?","Delete only unconfirmed suggestions?")){
                    runTask{app,_->ScanSuggestionStore(app).clear();tr("ล้างแล้ว","Cleared")}
                }
            }
        }
        button(tr("สอน AI • ให้ทายก่อน","Teach AI • review guesses"),primary=true) { startActivity(Intent(this,AIReviewActivity::class.java)) }
        button(tr("ทดสอบจากภาพในเครื่อง","Test local image"),primary=true) { picker(1) }
        button(tr("สอนจากภาพพรีวิวคอกสัตว์","Teach from a pen layout preview")) { picker(5) }
        label(tr("ทดสอบใช้ภาพตัด 1 วัตถุ • หากเป็นภาพเต็มจอ ให้เปิดหน้าสอน ลากกรอบ แล้วแตะทดสอบก่อนบันทึก",
            "Test one cropped object. For full screenshots open Teach, draw a box and tap Test before saving."),13f)
        for (type in release.global.samples.distinctBy { it.label.id }) {
            val stateName = if (type.label.state == "preview") tr("พรีวิว","Preview") else type.label.state
            label(tr("ส่วนกลาง • ","Global • ")+type.label.name(thai)+" · "+stateName)
        }
        if (state.bundledReview.isNotEmpty()) {
            label(tr("ชุดความรู้ที่ตรวจแล้ว • อ่านภาพเท่านั้น","Reviewed knowledge • read-only")+
                " · ${state.bundledReview.size}")
            for (type in state.bundledReview.distinctBy { it.label.id })
                label(type.label.name(thai))
        }
        label(tr("โมเดลและอัปเดต","Model and updates"),18f)
        button(tr("สร้างเวกเตอร์ใหม่จากภาพ","Rebuild from photos")) {
            runTask { app,_ -> VisionBrain.load(app,rebuild=true); tr("สร้างใหม่แล้ว","Rebuilt") }
        }
        if (release.version != data.original || data.previous != data.original)
            button(tr("ลบชุดดาวน์โหลด • ใช้รุ่นในแอป","Remove downloads • restore bundled AI"),danger=true) {
                confirm(tr("กลับไปใช้โมเดลใน APK โดยเก็บข้อมูลส่วนตัวไว้","Keep personal data and restore bundled AI?")) {
                    switch(data.original,remove=true)
                }
            }
        if (developer) {
            button(if (manage) tr("ซ่อนเครื่องมือนักพัฒนา","Hide developer tools")
                else tr("จัดการความรู้ AI • นักพัฒนา","AI knowledge • Developer"),primary=true) {
                manage = !manage
                render(data)
            }
        }
        if (developer && manage) {
            label(tr("เลือกเฉพาะตัวอย่างที่ตรวจแล้ว ห้ามใส่ข้อมูลส่วนตัวในชื่อ",
                "Select reviewed examples only. Keep private information out of labels."))
            button(tr("ตรวจภาพซ้ำและคุณภาพ","Check duplicates and quality")) {
                val ids = selected.toSet()
                runTask { _,s ->
                    val items = s.personal.filter { ids.isEmpty() || it.row in ids }
                    val count = items.indices.count { i ->
                        (0 until i).any { items[i].sample.vector.dot(items[it].sample.vector) >= .999 }
                    }
                    tr("ตัวอย่าง / ซ้ำ / คุณภาพต่ำสุด","Samples / duplicates / min quality")+
                        " · ${items.size} / $count / ${items.minOfOrNull { it.sample.quality } ?: "-"}"
                }
            }
            button(tr("ส่งออกความรู้ที่เลือก (.wfai)","Export selected knowledge (.wfai)")) { export(false) }
            button(tr("สร้างร่างรุ่น AI ใหม่","Draft a new AI version")) {
                val input = EditText(this).apply { hint = "1.1.1"; setSingleLine() }
                AlertDialog.Builder(this).setTitle(tr("รุ่นที่จะส่งไปลงนาม","Proposed version for signing"))
                    .setView(input).setPositiveButton(android.R.string.ok) { _,_ ->
                        val value = input.text.toString().trim()
                        if (value.matches(VERSION) && VisionReleases.newer(value,release.version)) export(false,value)
                        else status.text = tr("ระบุรุ่นที่ใหม่กว่า เช่น 1.1.1","Enter a newer version, e.g. 1.1.1")
                    }.show()
            }
            button(tr("ส่งออกเฉพาะภาพวัตถุที่เลือก (ZIP)","Export selected object photos (ZIP)")) { export(true) }
            button(tr("นำเข้า / รวมความรู้ .wfai","Import / merge .wfai")) {
                confirm(tr("นำเฉพาะชุดที่ยืนยันแล้วมาเพิ่มในความจำส่วนตัว","Add only reviewed samples to personal memory?")) { picker(4) }
            }
        }
        label(tr("ตัวอย่างส่วนตัว","Personal examples"),19f)
        if (rows.isEmpty()) label(tr("ยังไม่มีภาพที่สอนบนเครื่องนี้","No personal examples yet."))
        if (page > 0) button(tr("ก่อนหน้า","Previous")) { page--; runTask() }
        for (row in rows.drop(page*10).take(10)) {
            val type = row.sample.label
            val title = type.name(thai)+" · "+type.category+" · "+type.state.ifEmpty { "—" }
            data.images[row.row]?.let { image ->
                body.addView(ImageView(this).apply { setImageBitmap(image); contentDescription = title },-1,dp(104))
            }
            if (developer && manage) body.addView(CheckBox(this).apply {
                text = title; setTextColor(ink); isChecked = row.row in selected
                setOnCheckedChangeListener { _,yes -> if (yes) selected.add(row.row) else selected.remove(row.row) }
            }) else label(title)
            label(type.id+" · "+tr("คุณภาพ","Quality")+" "+String.format(Locale.US,"%.2f",row.sample.quality),13f)
            button(tr("แก้ชื่อประเภทส่วนตัว","Rename personal type")) { rename(type) }
            button(tr("ลบตัวอย่าง AI","Delete AI sample"),danger=true) {
                confirm(tr("ลบออกจาก AI เท่านั้น ภาพในคลังจุดอ้างอิงยังคงอยู่",
                    "Remove from AI memory? Original farm anchors are retained.")) {
                    runTask { app,_ ->
                        FarmStore(app).use { VisionStore(it).delete(row.row) }
                        VisionBrain.load(app)
                        tr("ลบแล้ว","Removed")
                    }
                }
            }
        }
        if ((page+1)*10 < rows.size) button(tr("ถัดไป","Next")) { page++; runTask() }
        button(tr("กลับ","Back")) { finish() }
        (body.parent as ScrollView).scrollTo(0,0)
    }

    private fun switch(next: String, download: Boolean=false, remove: Boolean=false) {
        selected.clear()
        page = 0
        runTask { app,_ ->
            VisionBrain.load(app,version=next,download=download,remove=remove)
            tr("ตรวจลายเซ็นแล้ว • AI พร้อมใช้งาน ","Signature verified • AI ready ")+next
        }
        if(download) status.text=tr("กำลังดาวน์โหลดและตรวจไฟล์ AI… ใช้รุ่นเดิมจนกว่าจะเสร็จ",
            "Downloading and verifying AI… Previous version remains active.")
    }

    private fun rename(type: Identity) {
        val th = EditText(this).apply { setSingleLine(); setText(type.th); hint = "ไทย" }
        val en = EditText(this).apply { setSingleLine(); setText(type.en); hint = "English" }
        AlertDialog.Builder(this).setView(column().apply { addView(th); addView(en) })
            .setTitle(tr("เปลี่ยนชื่อทุกจุดของประเภทนี้","Rename this type at every point"))
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok) { _,_ ->
                val a = th.text.toString().trim()
                val b = en.text.toString().trim()
                runTask { app,_ ->
                    FarmStore(app).use { db ->
                        VisionStore(db).rename(type,a,b)
                    }
                    VisionBrain.load(app)
                    tr("เปลี่ยนชื่อแล้ว","Renamed")
                }
            }.show()
    }

    private fun export(photos: Boolean, draft: String? = null) {
        if (selected.isEmpty()) {
            android.widget.Toast.makeText(this,tr("เลือกตัวอย่างส่วนตัวด้านล่างก่อน","Select personal examples below first"),
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        proposed = draft
        val message = if (photos) tr("ZIP มีภาพวัตถุจริง ตรวจภาพก่อนแบ่งปัน","ZIP contains real crops. Review before sharing.")
            else tr("บันทึกชื่อ ประเภท สถานะ และเวกเตอร์ โดยไม่มีภาพหรือพิกัด","Save names, types, states and vectors without photos or coordinates?")
        confirm(message+" · "+selected.size) { picker(if (photos) 3 else 2) }
    }

    private fun preview(frame: HarvestFrame,state: VisionState) {
        val choices = state.release.global.labels.filter { it.kind == Place.COW_PEN || it.kind == Place.CHICKEN_PEN }
        val box = VisionCropView(this,frame)
        val message = TextView(this).apply {
            setTextColor(ink)
            text = tr("ลากกรอบให้ครบหนึ่งคอก แล้วกดชื่อเพื่อยืนยัน • ไม่บันทึกพิกัด",
                "Outline one pen, then confirm its type. No farm coordinates are stored.")
        }
        val panel = column().apply {
            setPadding(dp(10),dp(10),dp(10),dp(10))
            setBackgroundColor(Color.WHITE)
            addView(message)
            addView(box,LinearLayout.LayoutParams(-1,0,1f))
        }
        val buttons = LinearLayout(this)
        val dialog = android.app.Dialog(this)
        fun action(title: String, label: Identity?) {
            buttons.addView(Button(this).apply {
                text = title
                isAllCaps = false
                minimumHeight = dp(48)
                if (label == null) {
                    styleButton(green, Color.WHITE)
                    setTextColor(Color.WHITE)
                }
                setOnClickListener {
                    if (busy) return@setOnClickListener
                    val crop = box.crop()
                    if (crop == null) {
                        message.text = tr("กรุณาลากกรอบรอบวัตถุ","Drag a box around the object first")
                        return@setOnClickListener
                    }
                    busy = true
                    message.text = tr("กำลังอ่านภาพ…","Reading crop…")
                    VisionBrain.task(this@VisionMemoryActivity,{ app,current ->
                        if (label == null) {
                            val found = BakeryEvidence.review(crop,current.reviewIndex.search(current.release.key,current.release.engine.extract(crop)))
                            (found.best?.name(thai) ?: tr("ยังไม่แน่ใจ","Uncertain"))+" · "+
                                found.choices.joinToString { it.label.name(thai)+" "+String.format(Locale.US,"%.3f",it.cosine) }
                        } else {
                            val name = label.copy(state="preview",states=(label.states+"preview").distinct())
                            FarmStore(app).use { VisionStore(it).teachPhoto(app.filesDir,crop,name,current.release) }
                            VisionBrain.load(app)
                            tr("บันทึกเฉพาะภาพตัดแล้ว • ลากกรอบถัดไป","Crop saved • outline the next pen")
                        }
                    }) { result ->
                        runOnUiThread {
                            busy = false
                            if (isDestroyed || isFinishing) return@runOnUiThread
                            if (!dialog.isShowing) { runTask(); return@runOnUiThread }
                            if (label != null && result.isSuccess) box.clear()
                            message.text = result.getOrElse { tr("ภาพซ้ำ ไม่ชัด หรือบันทึกไม่สำเร็จ","Duplicate, blurry or could not save") }
                        }
                    }
                }
            },LinearLayout.LayoutParams(0,-2,1f))
        }
        action(tr("ทดสอบ","Test"),null)
        for (type in choices) action(type.name(thai),type)
        panel.addView(buttons)
        panel.addView(Button(this).apply {
            text = tr("เสร็จสิ้น","Done")
            setOnClickListener { dialog.dismiss() }
        })
        dialog.setContentView(panel)
        dialog.setOnDismissListener {
            box.release()
            if (!isDestroyed && !isFinishing && !busy) runTask()
        }
        dialog.show()
        dialog.window?.setLayout(-1,-1)
    }

    private fun picker(code: Int) {
        val write = code == 2 || code == 3
        val intent = Intent(if (write) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
        intent.type = if (code == 1 || code == 5) "image/*" else if (write) "application/zip" else "*/*"
        if (write) intent.putExtra(Intent.EXTRA_TITLE,if (code == 2) "knowledge.wfai" else "objects.zip")
        runCatching { startActivityForResult(intent,code) }.onFailure { status.text = tr("ไม่มีตัวเลือกไฟล์","No file picker") }
    }

    @Deprecated("Activity document picker callback")
    override fun onActivityResult(request: Int,result: Int,data: Intent?) {
        super.onActivityResult(request,result,data)
        val uri = data?.data ?: return
        if (result != RESULT_OK || uri.scheme != "content" || (!developer && request !in listOf(1,5))) return
        if (request == 5) {
            busy = true
            VisionBrain.task(this,{ app,state ->
                requireNotNull(app.contentResolver.openInputStream(uri)).use(::readObject) to state
            }) { task ->
                runOnUiThread {
                    busy = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    task.onSuccess { preview(it.first,it.second) }
                        .onFailure { status.text = tr("อ่านไฟล์ภาพไม่ได้","Could not read image") }
                }
            }
            return
        }
        val ids = selected.toSet()
        runTask { app,state ->
            val resolver = app.contentResolver
            val key = state.release.key
            val rows = state.personal.filter { it.row in ids }
            when (request) {
                1 -> {
                    val frame = requireNotNull(resolver.openInputStream(uri)).use(::readObject)
                    val engine = state.release.engine
                    val original = state.reviewIndex.search(key,engine.extract(frame))
                    val review = MuffinColorReview.review(frame,original,state.reviewIndex.labels.map { it.id }.toSet(),
                        state.reviewIndex.thresholds)
                    val found = BakeryEvidence.review(frame,review.neighbors)
                    val text = (found.best?.name(thai) ?: if (found.choices.isEmpty()) tr("ไม่รู้จัก","Unknown")
                        else tr("ไม่แน่ใจ","Uncertain")) +
                        if (review.colorReviewed) "\n"+tr("ตรวจสีผลไม้ประกอบ","Fruit color reviewed") else ""
                    text+"\n"+found.choices.joinToString("\n") {
                        it.label.name(thai)+" · cosine "+String.format(Locale.US,"%.3f",it.cosine)
                    }+"\n"+String.format(Locale.US,"%.1f ms · native heap %d KiB",engine.elapsedMs,
                        android.os.Debug.getNativeHeapAllocatedSize()/1024)
                }
                2,3 -> {
                    require(rows.isNotEmpty() && rows.size == ids.size)
                    requireNotNull(resolver.openOutputStream(uri,"wt")).use { out ->
                        if (request == 2) Knowledge.write(out,key,rows.map { it.sample },proposed)
                        else ZipOutputStream(out.buffered()).use { zip ->
                            for ((i,row) in rows.withIndex()) {
                                zip.putNextEntry(ZipEntry(row.sample.label.id+"/$i.png").apply { time=0 })
                                requireNotNull(row.image).inputStream().use { it.copyTo(zip) }
                                zip.closeEntry()
                            }
                        }
                    }
                    tr("ส่งออกแล้ว","Exported")
                }
                else -> {
                    val samples = requireNotNull(resolver.openInputStream(uri)).use { Knowledge.read(it,key) }
                    val added = FarmStore(app).use { VisionStore(it).import(samples,key) }
                    VisionBrain.load(app)
                    tr("เพิ่มแล้ว ","Added ")+added
                }
            }
        }
    }
}
