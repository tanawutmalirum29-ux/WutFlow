package com.wutflow.app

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
    private val green = Color.rgb(19,109,83)
    private val ink = Color.rgb(20,57,49)
    private fun dp(n: Int) = (resources.displayMetrics.density*n).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Float=15f) = TextView(this).apply {
        text = value; textSize = size; setTextColor(ink); setPadding(0,dp(7),0,dp(7))
        body.addView(this)
    }
    private fun button(value: String, primary: Boolean=false, danger: Boolean=false, action: ()->Unit) {
        body.addView(Button(this).apply {
            text = value
            isAllCaps = false
            minimumHeight = dp(48)
            setPadding(dp(10),dp(8),dp(10),dp(8))
            setTextColor(if (primary) Color.WHITE else if (danger) Color.rgb(148,45,31) else ink)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (primary) green else if (danger) Color.rgb(255,230,221) else Color.rgb(216,238,226))
            }
            setOnClickListener { if (!busy) action() }
        },LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(5) })
    }
    private fun confirm(message: String, action: ()->Unit) {
        AlertDialog.Builder(this).setMessage(message).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok) { _,_ -> action() }.show()
    }
    private data class Page(val state: VisionState,val used: Long,val images: Map<Long,Bitmap?>,
                            val previous: String,val original: String,val message: String)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = column().apply {
            val margin = dp(maxOf(16,(resources.configuration.screenWidthDp-520)/2))
            setPadding(margin,dp(12),margin,dp(20))
        }
        setContentView(ScrollView(this).apply {
            addView(body)
            setBackgroundColor(Color.rgb(239,247,240))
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
            val used = files.sumOf { it.length() } + current.index.samples.size*DIM*4L + current.release.bytes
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
            Page(current,used,images,repo.previous,repo.original,result)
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
        button(tr("‹ กลับ","‹ Back")) { finish() }
        label(tr("ความจำ AI","AI memory"),24f)
        status = label(data.message.ifEmpty { tr("พร้อมใช้ออฟไลน์","Ready offline") })
        label("MobileNetV3 Small Vision · AI ${release.version} · DB ${release.database}\n" +
            tr("โมเดล","Model")+" ${release.key.version} · ${release.bytes} B · ${DIM}D")
        label(tr("เรียนรู้แล้ว","Learned types")+" ${state.index.labels.size} · "+
            tr("ภาพส่วนตัว","Photos")+" ${rows.count { it.image != null }}\n"+
            tr("เวกเตอร์ส่วนกลาง","Global vectors")+" ${release.global.samples.size} · "+
            tr("ส่วนตัว","Personal")+" ${rows.size} · ~${data.used/1024} KiB")
        if (state.index.samples.isEmpty()) label(tr("ยังไม่มีตัวอย่าง แตะ W เลือกสำรวจฟาร์ม แล้วสอน AI จากภาพที่ยังไม่รู้จัก",
            "No examples yet. Choose Survey farm in W and teach an unknown crop."))
        button(tr("ทดสอบจากภาพในเครื่อง","Test local image"),primary=true) { picker(1) }
        button(tr("สอนจากภาพพรีวิวคอกสัตว์","Teach from a pen layout preview")) { picker(5) }
        label(tr("เลือกรูปแปลงนา เมนูเมล็ดพันธุ์ เคียว เตาอบ หรือโรงผลิตนม • ไม่บันทึกรูปหรือตำแหน่ง",
            "Choose a field, seed picker, sickle, bakery or dairy image. Photos and positions are not saved."),13f)
        for (type in release.global.samples.distinctBy { it.label.id }) {
            val stateName = if (type.label.state == "preview") tr("พรีวิว","Preview") else type.label.state
            label(tr("ส่วนกลาง • ","Global • ")+type.label.name(thai)+" · "+stateName)
        }
        label(tr("โมเดลและอัปเดต","Model and updates"),18f)
        button(tr("สร้างเวกเตอร์ใหม่จากภาพ","Rebuild from photos")) {
            runTask { app,_ -> VisionBrain.load(app,rebuild=true); tr("สร้างใหม่แล้ว","Rebuilt") }
        }
        button(tr("ตรวจรุ่น AI บน GitHub","Check AI version on GitHub")) {
            runTask { app,s ->
                version = VisionReleases(app).latest()
                if (VisionReleases.newer(requireNotNull(version),s.release.version))
                    tr("พบรุ่นใหม่ ","Update available ")+version else tr("เป็นรุ่นล่าสุดแล้ว","Up to date")
            }
        }
        version?.takeIf { VisionReleases.newer(it,release.version) }?.let { next ->
            button(tr("ดาวน์โหลด / ทำต่อ ","Download / resume ")+next) { switch(next,true) }
        }
        if (release.version != data.previous)
            button(tr("ย้อนรุ่น ","Rollback to ")+data.previous) { switch(data.previous) }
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
            tr("ตรวจลายเซ็นแล้ว • ","Signature verified • ")+next
        }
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
                        db.load()?.let { runOnUiThread { FloatingOverlayService.refreshFarm(it) } }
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
                    setBackgroundColor(green)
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
                            val found = current.index.search(current.release.key,current.release.engine.extract(crop))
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

    private fun testImage(uri: android.net.Uri) {
        busy = true
        status.text = tr("กำลังตรวจภาพ…","Checking image…")
        VisionBrain.task(this,{ app,state ->
            val frame = requireNotNull(app.contentResolver.openInputStream(uri)).use(::readObject)
            val photo = PhotoReview.inspect(frame,thai)
            if (photo!=null) return@task photo to tr("ตรวจภาพแล้ว · ไม่บันทึก","Checked · no data saved")
            val engine = state.release.engine
            val found = state.index.search(state.release.key,engine.extract(frame))
            val text = found.best?.name(thai) ?: if (found.choices.isEmpty()) tr("ไม่รู้จัก","Unknown")
                else tr("ไม่แน่ใจ","Uncertain")
            null to (text+"\n"+found.choices.joinToString("\n") {
                it.label.name(thai)+" · cosine "+String.format(Locale.US,"%.3f",it.cosine)
            }+"\n"+String.format(Locale.US,"%.1f ms · native heap %d KiB",engine.elapsedMs,
                android.os.Debug.getNativeHeapAllocatedSize()/1024))
        }) { task ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                task.onSuccess { (review,message) ->
                    status.text = message
                    (body.parent as ScrollView).scrollTo(0,0)
                    if (review!=null) {
                        val content = ScrollView(this).apply { addView(review.view(this@VisionMemoryActivity,thai)) }
                        AlertDialog.Builder(this).setView(content).setPositiveButton(tr("ปิด","Close"),null)
                            .show().window?.setLayout(-1,-2)
                    }
                }.onFailure { status.text = tr("อ่านไฟล์ภาพไม่ได้","Could not read image") }
            }
        }
    }

    @Deprecated("Activity document picker callback")
    override fun onActivityResult(request: Int,result: Int,data: Intent?) {
        super.onActivityResult(request,result,data)
        val uri = data?.data ?: return
        if (result != RESULT_OK || uri.scheme != "content" || (!developer && request !in listOf(1,5))) return
        if (request == 1) {
            testImage(uri)
            return
        }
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
