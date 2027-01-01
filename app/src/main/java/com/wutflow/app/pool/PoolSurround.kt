package com.wutflow.app.pool

import kotlin.math.*

/** All three regions are independent measurements. Top group icons can
 * duplicate balls on the cloth. A missing rack or hidden slot is unknown. */
internal data class PoolSurround(
    val tray:Int?=null, val leftGroup:Int?=null, val rightGroup:Int?=null
) {
    companion object {
        fun read(f:Pixels,b:Bounds):PoolSurround {
            val h=b.h
            if (h<150) return PoolSurround()
            fun bright(c:Int)=maxOf(c shr 16,c shr 8 and 255,c and 255)
            fun low(c:Int)=minOf(c shr 16,c shr 8 and 255,c and 255)
            fun coloured(c:Int)=bright(c)>=70 && bright(c)-low(c)>=38 || low(c)>=142

            // Each top group has seven bordered circles. Require evidence
            // of the empty sockets too, so a plain margin isn't a group.
            fun group(fromLeft:Boolean):Int? {
                val y=b.t-(h*.164).roundToInt()
                val r=max(4,(h*.036).roundToInt())
                if (y-r<0) return null
                var occupied=0
                repeat(7) { index ->
                    val dx=((.005+.097*index)*b.w/2).roundToInt()
                    val x=if (fromLeft) b.l+dx else b.r-dx
                    if (x-r<0 || x+r>=f.w) return null
                    var colour=0
                    var dark=0
                    var rim=0
                    for (k in 0 until 20) {
                        val a=k*PI/10
                        val c=f[x+(.62*r*cos(a)).roundToInt(),y+(.62*r*sin(a)).roundToInt()]
                        if (coloured(c)) colour++
                        if (bright(c)<58 && bright(c)-low(c)<24) dark++
                        // Lower edge has a pale highlight, even on empty slots.
                        if (k in 2..8 && (-2..2).any { dr ->
                            val j=y+((r+dr)*sin(a)).roundToInt()
                            val i=x+((r+dr)*cos(a)).roundToInt()
                            i in 0 until f.w && j in 0 until f.h && low(f[i,j])>69
                        }) rim++
                    }
                    if (rim<3) return null
                    if (colour>=8) occupied++ else if (dark<14) return null
                }
                return occupied
            }

            // Find two vertical rails with a dark channel between them.
            // Search relative to table size, then walk the stack from below.
            fun tray():Int? {
                val radius=h*.0305
                val r=radius.roundToInt()
                val lo=b.r+(h*.14).roundToInt()
                val hi=min(f.w-1,b.r+(h*.30).roundToInt())
                val bottom=b.b+(h*.012).roundToInt()
                if (hi-lo<2*r || bottom+r>=f.h) return null
                fun edge(x:Int):Int {
                    var votes=0
                    for (k in 0 until 32) {
                        val c=f[x,b.t+(h*(.20+.77*k/32)).roundToInt()]
                        if (low(c)>68 && bright(c)-low(c)<64) votes++
                    }
                    return votes
                }
                val votes=IntArray(hi-lo+1) { edge(lo+it) }
                var centre=-1
                var score=0
                for (i in votes.indices) {
                    if (votes[i]<14) continue
                    for (j in i+2*r..min(votes.lastIndex,i+(radius*2.65).roundToInt())) {
                        if (votes[j]<14) continue
                        val x=lo+(i+j)/2
                        val support=votes[i]+votes[j]-votes[(i+j)/2]
                        if (support>score) { score=support; centre=x }
                    }
                }
                if (centre<0 || score<32) return null
                var count=0
                var space=false
                for (index in 0 until 15) {
                    val y=bottom-(2*radius*index).roundToInt()
                    var ink=0
                    var dark=0
                    var black=0
                    // A cue crossing the gutter only fills a narrow chord.
                    for (k in 0 until 24) {
                        val a=k*PI/12
                        val c=f[centre+(.63*r*cos(a)).roundToInt(),y+(.63*r*sin(a)).roundToInt()]
                        if (coloured(c)) ink++
                        if (bright(c)<92 && !coloured(c)) dark++
                        if (bright(c)<24) black++
                    }
                    when {
                        ink>=12 || black>=16 && ink>=2 -> {
                            // A ball travelling down the channel above a gap
                            // is not evidence of a settled stack.
                            if (space) return null
                            count++
                        }
                        dark>=17 && black<14 -> space=true
                        !space -> return null
                    }
                }
                return count
            }
            return PoolSurround(tray(),group(true),group(false))
        }
    }
}

/** Values are also the closed vocabulary of the WP screen sidecar. */
internal enum class FrameIssue(val label:String) {
    OK("อ่านได้"), OVERLAY("หน้าผลเกม"), BLANK("เฟรมว่าง"), SIZE("ขนาดภาพไม่รองรับ"),
    CLOTH("แยกสีผ้าไม่ได้"), BOUNDS("หาขอบโต๊ะไม่ได้"), SHAPE("ขนาดหรือสัดส่วนโต๊ะไม่ชัด"),
    POCKETS("ปากหลุมไม่ครบ"), CLUTTER("พบวัตถุคล้ายลูกมากเกินไป"),
    NO_BALLS("ยังหาแนวลูกไม่ได้"), IDENTITY("ระบุลูกได้บางส่วน"), CUE("ยังไม่เห็นลูกขาวชัด"),
    COUNT("จำนวนบนผ้ากับรางยังไม่สอดคล้องกัน"), DETECTOR("ตัวอ่านภาพขัดข้อง")
}

internal class FrameAudit {
    // Same per-frame surface calibration used by the detector. No pixel buffer is retained.
    var felt:(Int)->Boolean={ false }
    var issue=FrameIssue.OK
    var prize:PoolPrize?=null
    var lockedTable=false
    var mask=0
    var candidates=0
    var box:Bounds?=null
    fun reject(reason:FrameIssue):Detection? { issue=reason; return null }
    fun observed(d:Detection) {
        issue=when {
            d.pockets.size!=6 -> FrameIssue.POCKETS
            d.balls.isEmpty() -> FrameIssue.NO_BALLS
            d.known.none { it.id==0 } -> FrameIssue.CUE
            !d.positionsOnly && d.countConflict -> FrameIssue.COUNT
            !d.positionsOnly && !d.ready -> FrameIssue.IDENTITY
            else -> FrameIssue.OK
        }
    }
}

/** Allow a short occlusion of one mouth only after two independent
 * captures of the same table agree. Never add it to the visible count. */
internal class PocketHistory {
    private var prior:List<V>?=null
    private var verified:List<V>?=null
    private var lastFull=0L

    fun reset() { prior=null; verified=null; lastFull=0L }

    fun observe(d:Detection,ms:Long):V? {
        val seen=d.pockets
        if (ms-lastFull !in 1..1500) reset()
        if (seen.size==6) {
            val prev=prior
            verified=if (prev!=null && seen.indices.all { (prev[it]-seen[it]).length()<.018 }) seen else null
            lastFull=ms
            prior=seen
            return null
        }
        prior=null
        val saved=verified ?: return null
        if (seen.size!=5) return null
        val remaining=saved.toMutableList()
        for (v in seen) {
            val match=remaining.singleOrNull { (it-v).length()<.018 } ?: return null
            remaining.remove(match)
        }
        return remaining.singleOrNull()
    }
}
