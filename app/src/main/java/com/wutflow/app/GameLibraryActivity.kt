package com.wutflow.app

import com.wutflow.app.WutStyle.styleButton
import com.wutflow.app.WutStyle.toolbar

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Opening the catalog reads the local cache. Only explicit user actions contact GitHub. */
class GameLibraryActivity : Activity() {
    private val thai by lazy { getSharedPreferences("MainActivity",MODE_PRIVATE).getBoolean("thai",true) }
    private fun tr(th: String,en: String) = if (thai) th else en
    private val worker = Executors.newSingleThreadExecutor()
    private val packs by lazy {
        VisionPacks(filesDir,if (BuildConfig.DEBUG && BuildConfig.APPLICATION_ID != "com.wutflow.app") "codex/smart-vision-040" else "main")
    }
    private val ink = WutStyle.ink
    private val green = WutStyle.primary
    private val selected = linkedSetOf<String>()
    private var category = ""
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var download: Button
    private var catalog = emptyList<GamePack>()
    private var installed = emptyMap<String,GamePack>()
    private var busy = false
    private fun dp(n: Int) = (resources.displayMetrics.density*n).roundToInt()
    private fun size(n: Long) = if (n < 1024) "$n B" else if (n < 1048576) String.format(Locale.US,"%.1f KB",n/1024.0)
        else String.format(Locale.US,"%.2f MB",n/1048576.0)
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(msg: String,scale: Float=15f) = TextView(this).apply {
        text = msg; textSize = scale; setTextColor(ink); setPadding(dp(6),dp(5),dp(6),dp(5))
    }
    private fun button(msg: String,color: Int=green,action: ()->Unit) = Button(this).apply {
        text = msg; isAllCaps = false; textSize = 14f; styleButton(if (color == ink) WutStyle.soft else color, if (color == ink) ink else Color.WHITE)
        setOnClickListener { if (!busy) action() }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = column()
        page.setBackgroundColor(WutStyle.canvas)
        page.setOnApplyWindowInsetsListener { view,insets ->
            @Suppress("DEPRECATION")
            view.setPadding(dp(14)+insets.systemWindowInsetLeft,dp(10)+insets.systemWindowInsetTop,
                dp(14)+insets.systemWindowInsetRight,dp(10)+insets.systemWindowInsetBottom)
            insets
        }
        body = column()
        page.addView(ScrollView(this).apply { addView(body) },LinearLayout.LayoutParams(-1,0,1f))
        status = label("",13f)
        page.addView(status)
        download = button("") {
            val batch = catalog.filter { it.id in selected }
            runTask {
                batch.forEachIndexed { i,pack ->
                    var last = -1
                    packs.install(pack) { bytes ->
                        val pct = (100L*bytes/pack.bytes).toInt()
                        if (pct != last) {
                            last = pct
                            runOnUiThread {
                                status.text = String.format(Locale.getDefault(),"%d/%d  %s   %d%%",i+1,batch.size,pack.id,pct)
                            }
                        }
                    }
                }
                tr("บันทึกแล้ว • พร้อมใช้ข้อมูลในเครื่อง","Saved offline • available on this device.")
            }
        }
        page.addView(download)
        setContentView(page)
        runTask { tr("กดตรวจเวอร์ชันเพื่อเชื่อมต่อ GitHub","Check versions to contact GitHub.") }
    }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
    private fun runTask(action: ()->String) {
        busy = true
        status.text = tr("กำลังอ่านข้อมูล…","Reading…")
        download.isEnabled = false
        worker.execute {
            val message = runCatching(action).getOrElse {
                tr("ตรวจเน็ตและพื้นที่ว่าง แล้วกดอีกครั้งเพื่อทำต่อ","Check connection and storage, then retry to resume.")
            }
            val local = packs.local().associateBy { it.id }
            val items = (runCatching { packs.available() }.getOrDefault(emptyList())+local.values).distinctBy { it.id }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                installed = local
                catalog = items
                busy = false
                selected.retainAll(items.filter(::needsUpdate).map { it.id }.toSet())
                status.text = message
                render()
            }
        }
    }
    private fun needsUpdate(pack: GamePack): Boolean {
        val old = installed[pack.id] ?: return true
        return pack.version > old.version || (old.version == pack.version && old.files != pack.files)
    }
    private fun total() {
        val bytes = catalog.filter { it.id in selected }.sumOf { it.bytes.toLong() }
        download.isEnabled = selected.isNotEmpty() && !busy
        download.text = String.format(Locale.getDefault(),tr("ดาวน์โหลด %d รายการ   ·   %s",
            "Download %d packs   ·   %s"),selected.size,size(bytes))
    }
    private fun render() {
        body.removeAllViews()
        body.addView(toolbar(tr("คลังข้อมูล Hay Day","Hay Day library"), tr("กลับ","Back")))
        body.addView(label(tr("เลือกเฉพาะสิ่งที่มีในฟาร์ม • หลังดาวน์โหลดใช้งานออฟไลน์ได้",
            "Choose objects on your farm. Installed packs work offline.")))
        body.addView(button(tr("ตรวจเวอร์ชันจาก GitHub","Check GitHub for updates")) {
            runTask { packs.refresh(); tr("ตรวจรายการแล้ว","Catalog refreshed.") }
        })
        val categories = linkedMapOf("" to tr("ทั้งหมด","All"),"crop" to tr("พืช","Crops"),
            "animal" to tr("สัตว์","Animals"),"machine" to tr("เครื่องผลิต","Machines"),
            "building" to tr("อาคาร","Buildings"),"ai" to "AI","ui" to "UI")
        val tabs = LinearLayout(this).apply { setPadding(0,dp(8),0,dp(8)) }
        for ((key,name) in categories) tabs.addView(button(name,if (category == key) green else ink) {
            category = key; render()
        }, LinearLayout.LayoutParams(-2,-2).apply { marginEnd = dp(5) })
        body.addView(HorizontalScrollView(this).apply { addView(tabs) })
        if (category.isEmpty() || category == "ai") {
            val release = VisionBrain.state?.release
            val info = release?.let { "v"+it.version+" · "+size(it.bytes.toLong())+" · "+tr("พร้อมใช้","Ready") }
                ?: tr("ตรวจสถานะ","Check status")
            body.addView(button("MobileNetV3 Small Vision · "+info) {
                startActivity(android.content.Intent(this,VisionMemoryActivity::class.java))
            })
        }
        val items = catalog.filter { category.isEmpty() || it.category == category }
        body.addView(LinearLayout(this).apply {
            addView(button(tr("เลือกทั้งหมวด","Select category")) {
                selected.addAll(items.filter(::needsUpdate).map { it.id }); render()
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(button(tr("ล้างการเลือก","Clear selection"),ink) { selected.clear(); render() },
                LinearLayout.LayoutParams(0,-2,1f))
        })
        if (items.isEmpty() && category != "ai") body.addView(label(if (catalog.isEmpty()) tr("กดตรวจเวอร์ชันเพื่อรับรายการครั้งแรก",
            "Check GitHub to download the initial catalog.") else tr("ยังไม่มีชุดในหมวดนี้","No packs in this category yet.")))
        for (pack in items) {
            val name = pack.name(thai)
            val old = installed[pack.id]
            val images = pack.files.count { it.role in listOf("identify","locate","state") }
            val type = when {
                pack.category == "ai" -> tr("โมเดล AI","AI model")
                images > 0 -> tr("ภาพ ","Images ") + images
                else -> tr("ข้อมูลชื่อและสถานะ","Names and states")
            }
            val state = if (old == null) "" else if (needsUpdate(pack)) tr(" • มีอัปเดต"," • Update")
                else tr(" • ในเครื่อง"," • Installed")
            body.addView(CheckBox(this).apply {
                text = String.format(Locale.getDefault(),"%s   ·   v%d%s%n%s   ·   %s",
                    name,pack.version,state,type,size(pack.bytes.toLong()))
                setTextColor(ink)
                textSize = 15f
                isChecked = pack.id in selected
                isEnabled = needsUpdate(pack)
                setOnCheckedChangeListener { box,checked ->
                    if (busy) { box.isChecked = pack.id in selected; return@setOnCheckedChangeListener }
                    if (checked) selected.add(pack.id) else selected.remove(pack.id)
                    total()
                }
            })
            if (old != null) body.addView(button(tr("ลบชุด ","Remove ") + name,Color.rgb(155,68,52)) {
                AlertDialog.Builder(this).setMessage(tr("ลบไฟล์ดาวน์โหลดนี้และคงผังส่วนตัวไว้หรือไม่",
                    "Remove this downloaded pack and keep the private farm?"))
                    .setNegativeButton(android.R.string.cancel,null)
                    .setPositiveButton(android.R.string.ok) { _,_ ->
                        runTask { packs.remove(old); tr("ลบชุดแล้ว","Pack removed.") }
                    }.show()
            })
        }
        total()
    }
}
