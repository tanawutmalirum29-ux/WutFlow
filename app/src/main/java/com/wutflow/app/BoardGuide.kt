package com.wutflow.app

import kotlin.math.min
import kotlin.math.roundToInt

/** The user frame restricts the search. Only actual painted rails establish the camera. */
internal object BoardGuide {
    fun initial(view: LivePlotViewport): BoardFrame {
        val width = min(view.width*.22,view.height*.23)
        return BoardFrame((view.left+view.width*.38)/view.displayWidth,
            (view.top+view.height*.42)/view.displayHeight,
            width/view.displayWidth,1.37*width/view.displayHeight)
    }

    fun corners(box: BoardFrame, view: LivePlotViewport): List<CalibrationPoint> {
        val l = box.cx-box.width/2
        val r = box.cx+box.width/2
        val t = box.cy-box.height/2
        val b = box.cy+box.height/2
        val rise = box.width*.49*view.displayWidth/view.displayHeight
        fun p(x: Double,y: Double) = CalibrationPoint((x*1e6).roundToInt(),(y*1e6).roundToInt())
        return listOf(p(l,t+rise),p(r,t),p(r,b-rise),p(l,b))
    }

    fun fit(box: BoardFrame,view: LivePlotViewport,scale: Double=1.0,dx: Double=0.0,dy: Double=0.0): BoardFrame {
        val maxWidth = min((view.width-1).toDouble(),(view.height-1)/1.37).coerceAtLeast(0.0)
        val w = (box.width*view.displayWidth*scale).coerceIn(min(32.0,maxWidth),maxWidth)
        val h = w*1.37
        fun clamp(pos: Double,start: Int,len: Int,size: Double): Double {
            val room = (len-1-size).coerceAtLeast(0.0)
            return start+size/2+(pos-start-size/2).coerceIn(0.0,room)
        }
        return BoardFrame(clamp(box.cx*view.displayWidth+dx,view.left,view.width,w)/view.displayWidth,
            clamp(box.cy*view.displayHeight+dy,view.top,view.height,h)/view.displayHeight,
            w/view.displayWidth,h/view.displayHeight)
    }

    fun drag(box: BoardFrame,view: LivePlotViewport,index: Int,dx: Double,dy: Double): BoardFrame {
        if (index == 0 || index == 3) return fit(box,view,dx=dx,dy=dy)
        val point = corners(box,view)[index]
        val x = (point.x/1e6-box.cx)*view.displayWidth
        val y = (point.y/1e6-box.cy)*view.displayHeight
        return fit(box,view,1+(dx*x+dy*y)/(x*x+y*y).coerceAtLeast(1.0))
    }

    fun matches(expected: BoardFrame,actual: BoardFrame): Boolean =
        kotlin.math.abs(expected.cx-actual.cx) < expected.width*.35 &&
        kotlin.math.abs(expected.cy-actual.cy) < expected.height*.35 &&
        actual.width/expected.width in .72..1.32 && actual.height/expected.height in .72..1.32
}
