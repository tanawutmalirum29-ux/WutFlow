package com.wutflow.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** A one-shot read with local numbering. Never persist images, labels or camera state. */
internal data class PhotoReview(val frame: HarvestFrame,val hits: List<Detection>,val note: String = "") {
    companion object {
        fun inspect(f: HarvestFrame,thai: Boolean): PhotoReview? {
            val menu = ProductionMenu.find(f,null)
            if (menu==null) FieldMenu.find(f,null)?.let { return PhotoReview(f,emptyList(),it.text(thai)) }
            val machines = MachineVision.detect(f,null,menu,photo=true)
            if (menu!=null && machines.isEmpty()) return PhotoReview(f,emptyList(),
                if (thai) "พบเมนูผลิต · ยังไม่รู้จักเครื่อง" else "Production menu · unknown machine")
            val fields = if (menu!=null) emptyList() else FieldVision.detect(f,null)
            val hits = (machines+fields).mapIndexed { i,hit -> hit.copy(id=i+1) }
            return if (hits.isEmpty()) null else PhotoReview(f,hits)
        }
    }

    fun view(context: Context,thai: Boolean): LinearLayout {
        fun dp(v: Int) = (context.resources.displayMetrics.density*v).roundToInt()
        val ink = Color.rgb(15,52,41)
        fun label(textValue: String,size: Float=15f) = TextView(context).apply {
            text = textValue
            textSize = size
            setTextColor(ink)
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12),dp(12),dp(12),dp(12))
            setBackgroundColor(Color.rgb(241,247,243))
        }
        body.addView(label(if (thai) "ผลตรวจภาพในเครื่อง" else "Local image review",19f).apply {
            setTypeface(typeface,Typeface.BOLD)
        })
        val scan = VisionScan(hits,false,false)
        body.addView(VisionPreview(context,ObjectAtlas(),scan,frame),LinearLayout.LayoutParams(-1,
            dp(minOf(370,(context.resources.configuration.screenWidthDp-56)*frame.h/frame.w))).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })
        if (note.isNotEmpty()) body.addView(label(note,17f))
        for ((_,group) in hits.groupBy { it.label }) {
            val item = group.first()
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            val numbers = group.joinToString(", ") { "#${it.id}" }
            line.addView(label(numbers,14f).apply {
                gravity = Gravity.CENTER
                setTypeface(typeface,Typeface.BOLD)
                setPadding(dp(8),dp(3),dp(8),dp(3))
                background = GradientDrawable().apply {
                    setColor(fieldColor(item.label?.kind))
                    cornerRadius = dp(6).toFloat()
                }
            },LinearLayout.LayoutParams(-2,-2).apply { marginEnd = dp(9) })
            line.addView(label(requireNotNull(item.label).visionName(thai)))
            body.addView(line,LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(5) })
        }
        body.addView(label(if (thai) "หมายเลขกำกับบริเวณที่เห็นในภาพนี้เท่านั้น\nไม่ได้นับจำนวนช่องหรือบันทึกลงแผนที่"
            else "Numbers refer to visible regions in this image.\nNo tile count or map changes.",13f).apply {
            setTextColor(Color.rgb(71,100,88))
            setPadding(0,dp(8),0,0)
        })
        return body
    }
}
