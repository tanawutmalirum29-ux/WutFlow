package com.wutflow.app.pool

import com.wutflow.app.BuildConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.PriorityQueue
import kotlin.math.*

/** One inverse-geometry seed. The offset is lateral displacement on the
 * first leg, so a nearby table can reconstruct its own angle and length.
 * No shot can be authorised by this record. */
internal data class AtlasHint(
    val cue:V,val target:V,val blocker:V?,val radii:V,val pocket:Int,
    val kind:Int,val kick:Int?,val bank:Int?,val heading:Double,val side:Double,
    val percent:Int,val spin:V,val stability:Int,val rails:Int,val travel:Double,val obstacles:Int
) {
    fun project(route:LabRoute,radiusSum:Double):Double? {
        if (route.kick!=kick || route.bankRail!=bank || route.glance!=(kind==CAROM) ||
            route.indirect!=(kind>=RAIL) || route.approach<.001 ||
            abs(PoolAutoAim.error(route.angle,heading))>40) return null
        val offset=side*radiusSum/(radii.x+radii.y)
        return (route.angle+Math.toDegrees(atan2(offset,route.approach))+360)%360
    }
    companion object {
        const val DIRECT=0
        const val MOUTH=1
        const val RAIL=2
        const val CAROM=3

        fun blocker(balls:List<Ball>,cue:Ball,target:Ball):V? {
            if (balls.size<=2) return null
            val line=target.p-cue.p
            val axis=line.unit()
            val reach=line.length()
            return balls.asSequence().filter { it!==cue && it!==target }.minByOrNull {
                val v=it.p-cue.p
                (v-axis*((v dot axis).coerceIn(.0,reach))).length()
            }?.p
        }

        fun from(balls:List<Ball>,holes:List<V>,route:LabRoute,shot:Shot,kind:Int,
                 stability:Int,rails:Int,travel:Double):AtlasHint? {
            val slot=PoolMouths.slot(holes.getOrNull(route.pocket ?: return null) ?: return null)
            val cue=balls.singleOrNull { it.id==0 } ?: return null
            val target=balls.singleOrNull { it.id==route.ball && it.id!=0 } ?: return null
            val delta=PoolAutoAim.error(shot.angle,route.angle)
            val side=tan(Math.toRadians(delta))*route.approach
            val percent=(shot.power*100).roundToInt()
            if (slot<0 || route.finisher!=target.id || route.relayRail!=null ||
                abs(delta)>40 || abs(side)>.15 || percent !in 10..100) return null
            return AtlasHint(cue.p,target.p,blocker(balls,cue,target),V(cue.radius,target.radius),slot,
                kind,route.kick,route.bankRail,route.angle,side,percent,shot.spin,
                stability,rails,travel,balls.size-2)
        }
    }
}

/** Compact, immutable, model-specific data. A 6 x 32 x 32 prefix index
 * addresses fixed-width rows. Only the nearest few are decoded to objects. */
internal class ShotAtlas private constructor(
    val model:Model,val revision:Int,private val payload:ByteArray,
    private val start:Int,private val offsets:IntArray
) {
    val size get()=offsets.last()
    val retainedBytes get()=payload.size+offsets.size*Int.SIZE_BYTES
    private fun u8(pos:Int)=payload[pos].toInt() and 255
    private fun u16(pos:Int)=(u8(pos) shl 8) or u8(pos+1)
    private fun coord(pos:Int)=u16(pos)*.0001
    private fun point(pos:Int)=V(coord(pos),coord(pos+2))
    private fun decode(pos:Int)=AtlasHint(point(pos+8),point(pos+12),
        if (u16(pos+20)==NONE) null else point(pos+20),point(pos+16),
        u8(pos),u8(pos+1),u8(pos+2).takeIf { it!=0 }?.minus(1),
        u8(pos+3).takeIf { it!=0 }?.minus(1),u16(pos+24)*.01,
        u16(pos+26).toShort()*.00001,u8(pos+4),V(payload[pos+6]*.01,payload[pos+7]*.01),
        u8(pos+5),u8(pos+30),u16(pos+28)*.001,u8(pos+31))

    private data class Match(val position:Int,val cost:Double)
    fun lookup(cue:Ball,ball:Ball,blocker:V?,count:Int,slot:Int,spin:V,limit:Int=24):List<AtlasHint> {
        if (slot !in 0..5 || limit !in 1..64) return emptyList()
        val matches=PriorityQueue<Match>(limit,compareByDescending<Match>{it.cost}.thenByDescending{it.position})
        val xSpin=(spin.x*100).roundToInt()
        val ySpin=(spin.y*100).roundToInt()
        for (c in neighbours[PoolGrid.cell(cue.p)]) for (t in neighbours[PoolGrid.cell(ball.p)]) {
            val bucket=(slot*PoolGrid.COUNT+c)*PoolGrid.COUNT+t
            for (i in offsets[bucket] until offsets[bucket+1]) {
                val p=start+i*STRIDE
                if (abs(payload[p+6]-xSpin)>8 || abs(payload[p+7]-ySpin)>8) continue
                val dr=abs(coord(p+16)-cue.radius)+abs(coord(p+18)-ball.radius)
                if (dr>.009) continue
                val a=coord(p+8)-cue.p.x
                val b=coord(p+10)-cue.p.y
                val x=coord(p+12)-ball.p.x
                val y=coord(p+14)-ball.p.y
                var cost=a*a+b*b+1.5*(x*x+y*y)+dr*3
                if (cost>.32 || matches.size==limit && cost>=matches.peek()!!.cost) continue
                if (u8(p+31)!=count) cost+=.018
                if (blocker!=null && u16(p+20)!=NONE) {
                    val dx=coord(p+20)-blocker.x
                    val dy=coord(p+22)-blocker.y
                    cost+=min(.045,.16*(dx*dx+dy*dy))
                }
                if (matches.size==limit) {
                    if (cost>=matches.peek()!!.cost) continue
                    matches.remove()
                }
                matches.add(Match(p,cost))
            }
        }
        // Match quality first. Group very close layouts and use the
        // robustness, real simulated rail count, distance and force there.
        return matches.sortedWith(compareBy<Match> { (it.cost*250).toInt() }
            .thenByDescending { u8(it.position+5) }.thenBy { u8(it.position+30) }
            .thenBy { u16(it.position+28) }.thenBy { u8(it.position+4) }
            .thenBy { it.cost }.thenBy { it.position }).map { decode(it.position) }
    }

    internal fun entries():Sequence<AtlasHint> =(0 until size).asSequence().map { decode(start+it*STRIDE) }

    companion object {
        const val SCHEMA=1
        const val STRIDE=32
        const val MAX_ROWS=160_000
        const val MAX_BYTES=STRIDE*MAX_ROWS+256
        const val SIGNATURE_BYTES=32
        const val DYNAMICS=BuildConfig.WP_DYNAMICS_ID
        private const val MAGIC=0x57504153  // WPAS
        private const val NONE=65535
        private const val BUCKETS=6*PoolGrid.COUNT*PoolGrid.COUNT
        private val neighbours=Array(PoolGrid.COUNT,PoolGrid::neighbours)
        fun asset(version:String)="wp-atlas-v$SCHEMA-$version.bin"

        fun encode(model:Model,revision:Int,rows:List<AtlasHint>):ByteArray {
            require(model.practice==null && revision>=1 && rows.size in 1..MAX_ROWS)
            val buffer=ByteArrayOutputStream(rows.size*STRIDE+256)
            val out=DataOutputStream(buffer)
            fun unit(x:Double)=(x*10000).roundToInt()
            fun point(p:V) { out.writeShort(unit(p.x)); out.writeShort(unit(p.y)) }
            fun rounded(v:V)=V(unit(v.x)*.0001,unit(v.y)*.0001)
            out.writeInt(MAGIC)
            out.writeInt(SCHEMA)
            out.writeInt(revision)
            out.writeUTF(DYNAMICS)
            out.writeUTF(model.version)
            model.k.values().forEach(out::writeDouble)
            out.writeInt(rows.size)
            // Use quantised coordinates for both indexing and lookups on
            // reload, even for centres within 0.00005 of a grid boundary.
            for (h in rows.sortedBy { PoolGrid.index(it.pocket,rounded(it.cue),rounded(it.target)) }) {
                require(h.percent in 10..100 && h.pocket in 0..5 && h.stability in 0..100 &&
                    h.kind in 0..3 && abs(h.side)<=.15 && h.obstacles in 0..14 && h.spin.length()<=1.00001)
                out.writeByte(h.pocket);out.writeByte(h.kind)
                out.writeByte((h.kick ?: -1)+1);out.writeByte((h.bank ?: -1)+1)
                out.writeByte(h.percent);out.writeByte(h.stability)
                out.writeByte((h.spin.x*100).roundToInt());out.writeByte((h.spin.y*100).roundToInt())
                point(h.cue);point(h.target);point(h.radii)
                if (h.blocker==null) out.writeInt(-1) else point(h.blocker)
                out.writeShort(((h.heading+360)%360*100).roundToInt()%36000)
                out.writeShort((h.side*100000).roundToInt())
                out.writeShort((h.travel*1000).roundToInt().coerceIn(0,65535))
                out.writeByte(h.rails.coerceIn(0,255));out.writeByte(h.obstacles)
            }
            val raw=buffer.toByteArray()
            return raw+MessageDigest.getInstance("SHA-256").digest(raw)
        }

        /** Refuse stale, wrong-model and truncated data. The digest catches
         * file damage. Downloads also need a separately verified signature. */
        fun read(bytes:ByteArray,model:Model):ShotAtlas {
            require(bytes.size in 128..MAX_BYTES && model.practice==null)
            val length=bytes.size-SIGNATURE_BYTES
            val hash=MessageDigest.getInstance("SHA-256").apply { update(bytes,0,length) }.digest()
            require(MessageDigest.isEqual(hash,bytes.copyOfRange(length,bytes.size)))
            val data=DataInputStream(ByteArrayInputStream(bytes,0,length))
            require(data.readInt()==MAGIC && data.readInt()==SCHEMA)
            val revision=data.readInt()
            require(revision>0 && data.readUTF()==DYNAMICS && data.readUTF()==model.version)
            require(model.k.values().all { data.readDouble()==it })
            val count=data.readInt()
            require(count in 1..MAX_ROWS && data.available()==count*STRIDE)
            val start=length-count*STRIDE
            val offsets=IntArray(BUCKETS+1)
            val atlas=ShotAtlas(model,revision,bytes,start,offsets)
            var previous=-1
            for (i in 0 until count) {
                val p=start+i*STRIDE
                val slot=atlas.u8(p)
                val kind=atlas.u8(p+1)
                val kick=atlas.u8(p+2)
                val rail=atlas.u8(p+3)
                require(slot<6 && kind<=3 && kick<=4 && rail<=4 &&
                    atlas.u8(p+4) in 10..100 && atlas.u8(p+5)<=100 && atlas.u8(p+31)<=14)
                require(kind==AtlasHint.CAROM || (kind==AtlasHint.RAIL)==(kick>0 || rail>0))
                require(atlas.u16(p+8)<=20000 && atlas.u16(p+10)<=10000 &&
                    atlas.u16(p+12)<=20000 && atlas.u16(p+14)<=10000 &&
                    atlas.u16(p+16) in 140..400 && atlas.u16(p+18) in 140..400 &&
                    atlas.u16(p+24)<36000 && abs(atlas.u16(p+26).toShort().toInt())<=15000)
                val key=PoolGrid.index(slot,atlas.point(p+8),atlas.point(p+12))
                require(key>=previous)
                offsets[key+1]++
                previous=key
            }
            for (i in 1..BUCKETS) offsets[i]+=offsets[i-1]
            return atlas
        }
    }
}
