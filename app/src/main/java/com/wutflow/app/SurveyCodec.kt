package com.wutflow.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** The geometry and object photos have independent lifetimes from this replaceable cache. */
internal object SurveyCodec {
    const val LIMIT = WorldSurvey.MAX_EXPLORED

    fun encode(snapshot: SurveySnapshot): ByteArray = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use { s ->
            fun writeCell(cell: FarmCell) { s.writeInt(cell.col); s.writeInt(cell.row) }
            s.writeInt(1)
            require(snapshot.explored.size<=LIMIT && snapshot.crops.size<=LIMIT &&
                snapshot.visits.size<=FarmPlan.MAX_PLACES && snapshot.keys.size<=SceneKey.LIMIT)
            s.writeInt(snapshot.explored.size)
            snapshot.explored.forEach(::writeCell)
            s.writeInt(snapshot.crops.size)
            for ((cell,record) in snapshot.crops) {
                writeCell(cell)
                s.writeUTF(record.state.name)
                s.writeLong(record.observed)
                s.writeByte(record.score)
                s.writeLong(record.expectedAt ?: -1L)
            }
            s.writeInt(snapshot.visits.size)
            for ((id,visit) in snapshot.visits) {
                s.writeUTF(id)
                s.writeLong(visit.seen)
                s.writeByte(visit.positionScore)
                s.writeBoolean(visit.typeConfirmed)
            }
            s.writeInt(snapshot.keys.size)
            for (key in snapshot.keys) {
                val bytes = key.bytes()
                s.writeInt(bytes.size)
                s.write(bytes)
            }
            s.writeBoolean(snapshot.rails!=null)
            snapshot.rails?.let { rail ->
                require(rail.rgb.size==4*RailSample.LENGTH)
                s.writeDouble(rail.col)
                s.writeDouble(rail.row)
                rail.rgb.forEach { s.writeInt(it) }
            }
        }
    }.toByteArray()

    fun decode(bytes: ByteArray): SurveySnapshot = DataInputStream(ByteArrayInputStream(bytes)).use { s ->
        fun count(max: Int) = s.readInt().also { require(it in 0..max) }
        fun readCell() = FarmCell(s.readInt(),s.readInt())
        fun score() = s.readUnsignedByte().also { require(it<=100) }
        require(s.readInt()==1)
        val explored = List(count(LIMIT)) { readCell() }.toSet()
        val crops = buildMap {
            repeat(count(LIMIT)) {
                val cell = readCell()
                val state = WheatVisualState.valueOf(s.readUTF())
                put(cell,CropRecord(state,s.readLong(),score(),s.readLong().takeIf { it>=0 }))
            }
        }
        val visits = buildMap {
            repeat(count(FarmPlan.MAX_PLACES)) {
                val id = s.readUTF().also { require(it.length in 1..64) }
                put(id,ObjectVisit(s.readLong(),score(),s.readBoolean()))
            }
        }
        val keys = List(count(SceneKey.LIMIT)) {
            SceneKey.read(ByteArray(count(16384)).also { s.readFully(it) })
        }
        val rails=if (s.readBoolean()) {
            val x=s.readDouble()
            val y=s.readDouble()
            require(x.isFinite() && y.isFinite())
            RailSample(x,y,List(RailSample.LENGTH*4) { s.readInt() })
        } else null
        require(s.available()==0)
        SurveySnapshot(explored,crops,visits,keys,rails)
    }

    fun restrict(plan: FarmPlan, snapshot: SurveySnapshot): SurveySnapshot {
        val ids = plan.places.values.map { it.uid }.toSet()
        return snapshot.copy(crops=snapshot.crops.filterKeys { it in plan.wheatCells },
            visits=snapshot.visits.filterKeys { it in ids })
    }
}
