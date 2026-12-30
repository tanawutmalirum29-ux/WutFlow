package com.wutflow.app.pool

/** Short-lived outline IDs are independent of ball numbers. A prediction
 * may associate two observations, never create pixels or supply a number. */
internal class PoolTracks {
    private data class Track(val key:Int,val reading:Reading,val at:Long,val velocity:V,
                             val anchor:V=reading.center)
    private var tracks=emptyList<Track>()
    private var next=0
    var keys=emptyList<Int>()
        private set
    var moved=false
        private set
    var incomplete=false
        private set

    fun reset() {
        tracks=emptyList()
        keys=emptyList()
        moved=false
        incomplete=false
    }

    fun update(frame:Detection,ms:Long,moving:Boolean=false):Detection {
        val old=tracks.filter { ms-it.at in 1..350 }
        // Use the same identity threshold as the trajectory recorder.
        // A weak outline remains visible but cannot label a track or the UI.
        val input=frame.balls.map { b ->
            if (b.number!=null && b.confidence<.74) b.copy(number=null) else b
        }
        val noise=maxOf(.005,2.1/frame.table.h)
        val costs=old.map { track ->
            val dt=(ms-track.at)/1000.0
            val predicted=track.reading.center+track.velocity*dt
            DoubleArray(input.size) { j ->
                val b=input[j]
                val distance=(track.reading.center-b.center).length()
                val residual=(predicted-b.center).length()
                // Numbers and stripe/solid labels cannot pull the selected
                // object onto a different disk. Match outlines by geometry.
                val wasCue=track.reading.number==0
                val isCue=b.number==0
                val radiusError=kotlin.math.abs(track.reading.radius-b.radius)
                when {
                    distance>10*dt+noise || wasCue!=isCue -> Double.POSITIVE_INFINITY
                    isCue -> minOf(distance,residual)
                    radiusError>maxOf(noise,track.reading.radius*.45) -> Double.POSITIVE_INFINITY
                    minOf(distance,residual)>(if (moving) .24 else .12) -> Double.POSITIVE_INFINITY
                    else -> minOf(distance,residual)+radiusError
                }
            }
        }
        // Both ends must prefer this match. In a close tie start a fresh
        // track instead of assigning the same predecessor to two disks.
        fun nearest(indices:IntRange,cost:(Int)->Double):Int? {
            var best=Double.POSITIVE_INFINITY
            var second=Double.POSITIVE_INFINITY
            var index:Int?=null
            for (i in indices) {
                val value=cost(i)
                if (value<best) { second=best; best=value; index=i }
                else if (value<second) second=value
            }
            return index?.takeIf { second-best>noise*.5 }
        }
        val forward=old.indices.map { i -> nearest(input.indices) { costs[i][it] } }
        moved=false
        incomplete=false
        val current=input.mapIndexed { j,b ->
            val i=nearest(old.indices) { costs[it][j] }
            if (i==null || forward[i]!=j) {
                incomplete=true
                Track(next++,b,ms,V.ZERO)
            } else {
                val prior=old[i]
                val shift=b.center-prior.reading.center
                val distance=shift.length()
                // Rings blink around stationary balls while the player aims.
                // A short, noisy displacement is stronger evidence during a run.
                val threshold=when {
                    moving -> noise*1.25
                    b.number==0 && frame.ui.aimAngle!=null -> maxOf(noise,b.radius*.48)
                    b.number==0 -> maxOf(noise,b.radius*.34)
                    frame.missingBlockers || frame.ui.aimAngle!=null &&
                        (input.size!=old.size || b.number==null && prior.reading.number!=null) ->
                        maxOf(noise,b.radius*1.75)
                    frame.ui.meter!=null || frame.ui.aimAngle!=null || frame.ui.cueAngle!=null ->
                        maxOf(noise,b.radius*.95)
                    else -> maxOf(noise,b.radius*.45)
                }
                // At high frame rates a rolling ball can advance less than
                // one pixel per image. Keep the last significant position.
                val accumulate=moving || b.number==0 && frame.ui.aimAngle==null && frame.ui.cueAngle==null
                val advanced=distance>threshold || accumulate && (b.center-prior.anchor).length()>threshold
                if (advanced) moved=true
                val conflict=distance<=noise*2 && b.number!=null && prior.reading.number!=null &&
                    b.number!=prior.reading.number
                if (conflict && (b.number==0 || prior.reading.number==0)) incomplete=true
                Track(prior.key,if (conflict) b.copy(number=null,confidence=.35) else b,ms,
                    if (distance>noise) shift*(1000.0/(ms-prior.at)) else V.ZERO,
                    if (advanced || !accumulate) b.center else prior.anchor)
            }
        }
        keys=current.map { it.key }
        tracks=current
        return frame.copy(balls=current.map { it.reading })
    }
}

/** Independent evidence that play has returned to aim. A blinking ring can
 * move the fitted centre several pixels in either direction. Bound the whole
 * cloud for every outline and also reject a small but sustained drift. */
internal class PoolRestWindow {
    private data class Frame(val ms:Long,val centres:Map<Int,V>)
    private val frames=ArrayDeque<Frame>()

    fun reset()=frames.clear()

    fun stopped(d:Detection,keys:List<Int>,gauge:GaugeSample?,ms:Long):Boolean {
        if (gauge?.idle!=true || gauge.rest!=d.ui.meter || (d.ui.pull ?: 0.0)>.015 ||
            d.ui.aimAngle==null || d.ui.placing || (!d.positionsOnly && d.countConflict) || d.pockets.size<4 ||
            (d.balls.singleOrNull { it.number==0 }?.confidence ?: 0.0)<.74 ||
            keys.size!=d.balls.size || keys.toSet().size!=keys.size) {
            reset()
            return false
        }
        val now=keys.indices.associate { keys[it] to d.balls[it].center }
        val last=frames.lastOrNull()
        if (last!=null && (ms-last.ms !in 1..250 || last.centres.keys!=now.keys)) reset()
        frames.addLast(Frame(ms,now))
        while (ms-frames.first().ms>800 || frames.size>64) frames.removeFirst()
        if (frames.size<5 || ms-frames.first().ms<400) return false
        val span=frames.size/2
        for ((i,key) in keys.withIndex()) {
            val radius=d.balls[i].radius
            val points=frames.map { it.centres.getValue(key) }
            val limit=radius*.55
            for (j in points.indices) for (k in 0 until j)
                if ((points[j]-points[k]).length()>limit) return false
            var drift=V.ZERO
            for (j in 0 until span) drift+=points[points.lastIndex-j]-points[j]
            if (drift.length()>span*maxOf(.004,1.6/d.table.h)) return false
        }
        return true
    }
}
