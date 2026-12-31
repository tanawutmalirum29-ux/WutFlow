package com.wutflow.app.pool

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.edit
import com.wutflow.app.OverlayPanelViews
import org.json.JSONObject

// A cloud phone needs its connection to stay usable. The user confirms
// the practice table. Network status cannot identify a game mode.
internal fun poolAutoStartProblem(hasAccess:Boolean,landscape:Boolean):String?=when {
    !hasAccess -> "เปิด WutFlow • WP ฝึกแรง แล้วกลับเข้าเกม"
    !landscape -> "เปิด 8 Ball Pool เต็มจอแนวนอน"
    else -> null
}

/** A fresh consent is required even when returning to saved settings. */
internal class PoolAutoPanel(private val context:Context,private val ui:OverlayPanelViews,
    private val prefs:SharedPreferences) {
    // Permission to change spin lasts for one run, even across panel redraws.
    private var spin=false

    private fun settings()=LabSettings(
        mode=LabMode.entries.getOrNull(prefs.getInt("lab-mode",0)) ?: LabMode.PLAY,
        group=if (prefs.getInt("lab-mode",0)==LabMode.PLAY.ordinal) LabGroup.OPEN
            else LabGroup.entries.getOrNull(prefs.getInt("lab-group",0)) ?: LabGroup.OPEN,
        cap=prefs.getInt("lab-cap",75).coerceIn(1,100),
        fixed=prefs.getBoolean("lab-fixed",false),
        limit=prefs.getInt("lab-limit",10).coerceIn(1,100),
        depth=prefs.getInt("lab-depth",2).coerceIn(1,5),
        explore=prefs.getInt("lab-explore",20).coerceIn(0,100),
        spin=spin
    )

    fun startProblem()=poolAutoStartProblem(PoolPowerAccess.connected,
        context.resources.configuration.orientation==Configuration.ORIENTATION_LANDSCAPE)

    fun launch(access:()->Unit,start:(LabSettings)->Unit,manual:()->Unit,enabled:Boolean):View {
        val config=settings()
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        val gap=(4*context.resources.displayMetrics.density).toInt()
        fun row(view:View) {
            body.addView(view,LinearLayout.LayoutParams(-1,-2).apply { topMargin=gap })
        }

        var fixed=config.fixed
        val level=TextView(context).apply {
            textSize=18f
            gravity=Gravity.CENTER
            setTextColor(OverlayPanelViews.ACCENT)
        }
        val slider=SeekBar(context).apply {
            min=1
            max=100
            progress=config.cap
            contentDescription="เลือกแรง 1 ถึง 100 เปอร์เซ็นต์"
            progressTintList=android.content.res.ColorStateList.valueOf(OverlayPanelViews.ACCENT)
            thumbTintList=progressTintList
        }
        fun updateLevel() {
            level.text=context.getString(com.wutflow.app.R.string.pool_auto_pct,slider.progress)
        }
        updateLevel()
        slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar:SeekBar,v:Int,user:Boolean) {
                updateLevel()
                if (user) prefs.edit { putInt("lab-cap",v) }
            }
            override fun onStartTrackingTouch(bar:SeekBar)=Unit
            override fun onStopTrackingTouch(bar:SeekBar)=Unit
        })
        row(LinearLayout(context).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(slider,LinearLayout.LayoutParams(0,12*gap,1f))
            addView(level,LinearLayout.LayoutParams(16*gap,-2))
        })

        val modes=LinearLayout(context)
        fun select(exact:Boolean) {
            if (exact!=fixed) prefs.edit { putBoolean("lab-fixed",exact) }
            fixed=exact
            for (i in 0..1) {
                val button=modes.getChildAt(i) as android.widget.Button
                val selected=exact==(i==1)
                button.isSelected=selected
                ui.recolor(button,if (selected) OverlayPanelViews.PRIMARY else OverlayPanelViews.SURFACE)
            }
        }
        for ((index,title) in listOf("แรงไม่เกิน","ใช้แรงตามนี้").withIndex()) {
            val button=ui.button(title,OverlayPanelViews.SURFACE) { select(index==1) }
            modes.addView(button,LinearLayout.LayoutParams(0,-2,1f).apply { if (index==0) marginEnd=gap })
        }
        select(fixed)
        row(modes)
        // Only the current launch may opt into the untimed editor.
        val untimed=CheckBox(context).apply {
            text="เก็บครบทุกสี • ดำท้าย"
            textSize=14f
            setTextColor(Color.WHITE)
            isChecked=false
        }
        row(untimed)

        val hint=ui.note("",true)
        val permission=ui.button("เปิดสิทธิ์ W",OverlayPanelViews.ACCENT,access)
        val confirm=ui.button("▶ อัตโนมัติ",OverlayPanelViews.ACCENT) {
            // The start button is the only consent for this run.
            val chosen=config.copy(cap=slider.progress,fixed=fixed)
            spin=false
            start(if (untimed.isChecked) chosen.forPracticeTable() else chosen)
        }
        untimed.setOnCheckedChangeListener { _,checked ->
            confirm.text=if (checked) "▶ ออโต้สนามฝึก" else "▶ อัตโนมัติ"
        }
        // Start buttons sit on top so no scrolling is needed to begin.
        val starts=LinearLayout(context).apply {
            addView(permission,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=gap })
            addView(confirm,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=gap })
            addView(ui.button("เล็งเอง",OverlayPanelViews.PRIMARY,manual).apply { isEnabled=enabled },
                LinearLayout.LayoutParams(0,-2,1f))
        }
        // Keep the standard optional recording control before both Start actions.
        body.addView(ui.recordingCheckbox(prefs) {},0,LinearLayout.LayoutParams(-1,-2))
        body.addView(hint,1,LinearLayout.LayoutParams(-1,-2))
        body.addView(starts,2,LinearLayout.LayoutParams(-1,-2).apply { topMargin=gap })
        val summary=if (config.group==LabGroup.OPEN && config.mode==LabMode.PLAY && !config.spin && config.limit==10) ""
            else config.mode.title+" • "+config.group.title+" • "+config.limit+" ช็อต"+
                (if (config.spin) " • ปรับสปิน" else "")+"\n"
        // Android can change permissions or orientation while this panel
        // stays open. Never rebuild the controls or launch from a timer.
        val check=object:Runnable {
            override fun run() {
                val problem=startProblem()
                val details=if (untimed.isChecked) "ดำเก็บท้าย • เปิดปุ่มสามเหลี่ยมให้เห็น\n" else summary
                val text=(if (problem!=null) problem+"\n" else details)+
                    "เริ่ม = ยืนยันว่าเป็นสนามฝึกเดี่ยวฟรีที่อนุญาต"
                if (hint.text!=text) hint.text=text
                permission.visibility=if (PoolPowerAccess.connected) View.GONE else View.VISIBLE
                confirm.visibility=if (PoolPowerAccess.connected) View.VISIBLE else View.GONE
                val ready=enabled && problem==null
                if (confirm.isEnabled!=ready) {
                    confirm.isEnabled=ready
                    ui.recolor(confirm,if (ready) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE)
                }
                if (body.isAttachedToWindow) body.postDelayed(this,1000)
            }
        }
        body.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View)=check.run()
            override fun onViewDetachedFromWindow(v:View) { v.removeCallbacks(check) }
        })
        return body
    }

    fun options(redraw:()->Unit):View {
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        fun add(v:View,h:Int=-2) {
            body.addView(v,LinearLayout.LayoutParams(-1,h).apply { topMargin=8 })
        }
        fun note(s:String)=add(ui.note(s))
        fun check(label:String)=CheckBox(context).apply { text=label;setTextColor(Color.WHITE) }
        fun slider(key:String,title:String,minValue:Int,maxValue:Int,default:Int,suffix:String="") {
            val label=ui.note(title,true)
            add(label)
            val bar=SeekBar(context).apply {
                min=minValue
                max=maxValue
                progress=prefs.getInt(key,default)
                contentDescription=title
                label.text="$title  $progress$suffix"
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar:SeekBar,v:Int,user:Boolean) {
                        label.text="$title  $v$suffix"
                        if (user) prefs.edit { putInt(key,v) }
                    }
                    override fun onStartTrackingTouch(bar:SeekBar)=Unit
                    override fun onStopTrackingTouch(bar:SeekBar)=Unit
                })
            }
            add(bar)
        }
        val config=settings()
        val mode=config.mode
        val group=config.group
        for (m in LabMode.entries) add(ui.button(m.title,if (m==mode) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE) {
            prefs.edit { putInt("lab-mode",m.ordinal) }
            redraw()
        })
        note(when(mode) {
            LabMode.PLAY -> "เน้นลงหลุมและวางขาว"
            LabMode.LAB -> "เน้นทดสอบช็อตที่ยังมีข้อมูลน้อยหรือทำนายพลาดบ่อย"
            LabMode.HYBRID -> "เน้นลงหลุม สลับทดลองตามสัดส่วนที่กำหนด"
        })
        if (mode!=LabMode.PLAY) add(ui.button("เป้าหมาย • ${group.title}  ›",OverlayPanelViews.SURFACE) {
            prefs.edit { putInt("lab-group",(group.ordinal+1)%LabGroup.entries.size) }
            redraw()
        })
        slider("lab-limit","จำนวนช็อตสูงสุด",1,100,10)
        if (mode==LabMode.HYBRID) slider("lab-explore","สัดส่วนทดลอง",0,100,20,"%")
        slider("lab-depth","จำลองล่วงหน้า (ช็อต)",1,5,2)
        add(check("ให้ปรับสปินอัตโนมัติรอบนี้").apply {
            isChecked=spin
            setOnCheckedChangeListener { _,value -> spin=value }
        })
        return body
    }

    fun stats(state:JSONObject?):View {
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        fun add(v:View,h:Int=-2) {
            body.addView(v,LinearLayout.LayoutParams(-1,h).apply { topMargin=8 })
        }
        fun note(s:String)=add(ui.note(s))
        val memory=PoolExperiment(state ?: JSONObject())
        val rate=if (memory.scored==0) "–" else "%.1f%%".format(memory.potted*100.0/memory.scored)
        fun mean(k:String)=memory.mean(k)?.let { "%.3f".format(it) } ?: "–"
        add(ui.note("ผลการเล่นอัตโนมัติ",true))
        note("ทดลอง ${memory.trials} • ลูกเป้าลง $rate (${memory.potted}/${memory.scored})\n"+
            "คลาดจุดหยุด ${mean("endpoint")} H • มุม ${mean("angle")}°\nแรงคลาด ${mean("power")} จุดเปอร์เซ็นต์")
        val a=memory.curve.anchors()
        if (a.isEmpty()) note("กราฟแรงดึง → ความเร็ว รอข้อมูลสปินกลางอย่างน้อย 3 ครั้งต่อช่วง")
        else {
            note("แรงดึง 0–100% → ความเร็ว H/s\n"+a.joinToString("  ") { "%.0f%% → %.2f".format(it.percent,it.speed) })
            val top=a.maxOf { it.speed }
            add(object:View(context) {
                private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=OverlayPanelViews.ACCENT;strokeWidth=3f }
                override fun onDraw(canvas:Canvas) {
                    var prev:Pair<Float,Float>?=null
                    for (point in a) {
                        val x=6+(width-12)*(point.percent/100).toFloat()
                        val y=height-6-(height-12)*(point.speed/top).toFloat()
                        prev?.let { canvas.drawLine(it.first,it.second,x,y,p) }
                        canvas.drawCircle(x,y,5f,p)
                        prev=x to y
                    }
                }
            },(90*context.resources.displayMetrics.density).toInt())
        }
        return body
    }
}
