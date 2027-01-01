package com.wutflow.app.pool

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PoolProhibitionTest {
    // Geometric colour probes only, with no screen assets in the test suite.
    private fun read(h:Int,kind:String,heading:Boolean=true,redFelt:Boolean=false):V? {
        val f=Pixels(h*2,h,IntArray(h*2*h){ if (redFelt) 0xad1c00 else 0x2699bf })
        val b=Bounds(0,0,2*h,h)
        val cue=Reading(0,V(.25,.5),.0295,.95)
        val target=Reading(null,V(1.059,.5),.0295,.35)
        val r=(h*.0295).roundToInt()
        for (j in -r*2..r*2) for (i in -r*2..r*2) {
            val radius=hypot(i.toDouble(),j.toDouble())/r
            val rim=radius in .85..1.13
            val slash=abs(i+j)<=max(1,r/7) && radius<1
            val on=when(kind) {
                "mark" -> rim || slash
                "ball" -> radius<=1.05
                "stripe" -> radius<=1.05 && abs(j)<r*.75
                "circle" -> rim
                "line" -> slash
                else -> false
            }
            if (on) f.rgb[(h/2+j)*f.w+h+i]=0xdc2411
        }
        return PoolProhibition.find(f,b,if (heading) cue else null,if (heading) 0.0 else null,
            if (heading) emptyList() else listOf(target),redFelt)
    }

    @Test fun redSlashAndRimWithTwoOpenWindowsAreRequired() {
        for (h in listOf(260,389,640)) {
            for (heading in listOf(false,true)) for (redFelt in listOf(false,true)) {
                val point=requireNotNull(read(h,"mark",heading,redFelt))
                assertTrue((point-V(1.0,.5)).length()<.012)
                for (kind in listOf("ball","stripe","circle","line","cloth"))
                    assertNull("h=$h kind=$kind",read(h,kind,heading,redFelt))
            }
        }
    }
}
