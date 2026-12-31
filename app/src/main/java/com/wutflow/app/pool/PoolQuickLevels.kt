package com.wutflow.app.pool

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import com.wutflow.app.OverlayPanelViews

/** Small independently tappable row under the WP status, without rebuilding
 * the overlay or turning the status label's drag gesture into a click. */
internal class PoolQuickLevels(
    context:Context,
    private val ui:OverlayPanelViews,
    labels:List<String>,
    descriptions:List<String>,
    selected:Int,
    onSelect:(Int)->Unit
):LinearLayout(context) {
    init {
        require(labels.size==4 && descriptions.size==4)
        orientation=HORIZONTAL
        gravity=Gravity.CENTER
        val gap=(context.resources.displayMetrics.density*2+.5f).toInt()
        labels.forEachIndexed { index,label ->
            val button=Button(context).apply {
                text=label
                contentDescription=descriptions[index]
                setAllCaps(false)
                textSize=11f
                gravity=Gravity.CENTER
                typeface=Typeface.DEFAULT_BOLD
                includeFontPadding=false
                minHeight=0
                minWidth=0
                minimumHeight=0
                minimumWidth=0
                setPadding(0,0,0,0)
                stateListAnimator=null
                setTextColor(Color.WHITE)
                setOnClickListener { onSelect(index) }
            }
            addView(button,LayoutParams(0,-1,1f).apply {
                if(index>0) marginStart=gap
            })
        }
        showSelection(selected)
    }

    fun showSelection(index:Int) {
        for(i in 0 until childCount) {
            val b=getChildAt(i) as Button
            b.isSelected=i==index
            ui.recolor(b,if (b.isSelected) OverlayPanelViews.PRIMARY else OverlayPanelViews.SURFACE)
        }
    }
}
