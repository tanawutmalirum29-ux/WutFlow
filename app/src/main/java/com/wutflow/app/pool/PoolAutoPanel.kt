package com.wutflow.app.pool

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.core.content.edit
import com.wutflow.app.OverlayPanelViews
import org.json.JSONObject

/** A fresh consent is required even when returning to saved settings. */
internal class PoolAutoPanel(private val context:Context,private val ui:OverlayPanelViews,
    private val prefs:SharedPreferences) {
    fun view(state:JSONObject?,redraw:()->Unit,start:(LabSettings)->Unit):View {
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        fun add(v:View,h:Int=-2) {
            body.addView(v,LinearLayout.LayoutParams(-1,h).apply { topMargin=8 })
        }
        fun note(s:String)=add(ui.note(s))
        fun check(label:String)=CheckBox(context).apply { text=label;setTextColor(Color.WHITE) }
        fun slider(key:String,title:String,minValue:Int,maxValue:Int,default:Int,suffix:String=""):SeekBar {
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
            return bar
        }
        val memory=PoolExperiment(state ?: JSONObject())
        val rate=if (memory.scored==0) "–" else "%.1f%%".format(memory.potted*100.0/memory.scored)
        fun mean(k:String)=memory.mean(k)?.let { "%.3f".format(it) } ?: "–"
        add(ui.note("WP Autonomous Lab • ฝึกออฟไลน์",true))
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
        val mode=LabMode.entries[prefs.getInt("lab-mode",LabMode.HYBRID.ordinal)]
        val group=LabGroup.entries[prefs.getInt("lab-group",0)]
        for (m in LabMode.entries) add(ui.button(m.title,if (m==mode) OverlayPanelViews.ACCENT else OverlayPanelViews.SURFACE) {
            prefs.edit { putInt("lab-mode",m.ordinal) }
            redraw()
        })
        note(when(mode) {
            LabMode.PLAY -> "เน้นลงหลุมและวางขาว"
            LabMode.LAB -> "เน้นทดสอบช็อตที่ยังมีข้อมูลน้อยหรือทำนายพลาดบ่อย"
            LabMode.HYBRID -> "เน้นลงหลุม สลับทดลองตามสัดส่วนที่กำหนด"
        })
        add(ui.button("เป้าหมาย • ${group.title}  ›",OverlayPanelViews.SURFACE) {
            prefs.edit { putInt("lab-group",(group.ordinal+1)%LabGroup.entries.size) }
            redraw()
        })
        val cap=slider("lab-cap","แรงสูงสุด",20,100,75,"%")
        val explore=if (mode==LabMode.HYBRID) slider("lab-explore","สัดส่วนทดลอง",0,100,20,"%") else null
        val limit=slider("lab-limit","จำนวนช็อตสูงสุด",1,100,10)
        val depth=slider("lab-depth","จำลองล่วงหน้า (ช็อต)",1,5,2)
        val spin=check("อนุญาตปรับสปินอัตโนมัติ")
        add(spin)
        note("เล็งและยิงอัตโนมัติ • แตะ ■ สีแดงเพื่อหยุด\nเก็บภาพตัดโต๊ะและวิถีล่าสุด 100 ครั้งในเครื่อง เลือกส่งคลิปหลังหยุดได้เมื่อเปิดอัดหน้าจอ")
        add(ui.recordingCheckbox(prefs,redraw))
        val consent=check("ยืนยันว่าอยู่สนามฝึกเดี่ยวฟรี ออฟไลน์ และอนุญาตระบบอัตโนมัติ")
        add(consent)
        val launch=ui.button("เริ่ม WP Autonomous Lab",OverlayPanelViews.ACCENT) {
            if (consent.isChecked) start(LabSettings(mode,cap.progress,explore?.progress ?: 20,limit.progress,
                group,spin.isChecked,depth.progress))
        }
        launch.isEnabled=false
        consent.setOnCheckedChangeListener { _,on -> launch.isEnabled=on }
        add(launch)
        return body
    }
}
