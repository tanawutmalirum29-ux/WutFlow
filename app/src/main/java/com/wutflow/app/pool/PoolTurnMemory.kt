package com.wutflow.app.pool

/** Keep geometry for a stationary turn. A covered object remains on
 * the cloth. Only measured disks can acquire a position or an identity. */
internal class PoolTurnMemory {
    private data class Spot(val disk:Reading,val confirmed:Boolean,val vacantFrames:Int=0)
    private var spots=emptyList<Spot>()

    fun reset() { spots=emptyList() }

    fun project(d:Detection,drill:AimDrillVision?=null,centrePractice:Boolean=false,
                learnNew:Boolean=true):Detection {
        if (!d.positionsOnly || d.ui.placing ||
            (d.ui.meter==null && d.ui.aimAngle==null && d.ui.cueAngle==null)) {
            reset()
            return d
        }
        val next=ArrayList<Spot>()
        val available=spots.toMutableList()
        // Preserve the observation order and all indices of the painted guide.
        // A cue must have independent optical evidence in the current image.
        for (disk in d.balls) {
            if (disk.number==0) continue
            val prior=available.minByOrNull { (it.disk.center-disk.center).length() }
            val near=prior?.takeIf { (it.disk.center-disk.center).length()<=disk.radius*.75 }
            // Dragging a ball in the editor paints an enlarged translucent
            // disk. Keep all live detections, but do not learn new obstacles
            // from that overlay while the power bar is missing.
            if (!learnNew && near?.confirmed!=true) continue
            if (near!=null) available.remove(near)
            val paint=if (near!=null && disk.tint==null && !disk.darkDisk)
                disk.copy(tint=near.disk.tint) else disk
            next+=Spot(paint,near!=null)
        }
        val hidden=available.mapNotNull { spot ->
            if (!spot.confirmed || d.balls.any {
                (it.center-spot.disk.center).length()<.85*(it.radius+spot.disk.radius)
            }) return@mapNotNull null
            val clear=if (drill?.vacant(d,spot.disk)==true) spot.vacantFrames+1 else 0
            if (clear>=3) null else spot.copy(vacantFrames=clear)
        }
        // Never displace a visible disk with remembered geometry.
        if (!centrePractice && d.balls.size+hidden.size>16) {
            spots=next
            return d
        }
        spots=next+hidden
        if (hidden.isEmpty()) return d
        return d.copy(balls=d.balls+hidden.map { it.disk.copy(number=null,confidence=.35,remembered=true) })
    }
}
