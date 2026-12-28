package com.wutflow.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.json.JSONObject
import kotlin.math.abs

/** Separate lifetime from the replaceable Debug farm, its drafts and the confirmed sample index. */
internal class ObjectAtlasStore(context: Context, name: String = "vision-map.db") :
    SQLiteOpenHelper(context.applicationContext,name,null,1), java.io.Closeable {
    companion object {
        // Loading a new session or clearing the map must follow the previous session's last write.
        val queue = java.util.concurrent.Executors.newSingleThreadExecutor()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE atlas(id INTEGER PRIMARY KEY, data BLOB NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown atlas version")

    fun load(): ObjectAtlas = readableDatabase.rawQuery("SELECT data FROM atlas WHERE id=1",null).use {
        if (it.moveToFirst()) AtlasCodec.decode(it.getBlob(0)) else ObjectAtlas()
    }

    fun save(atlas: ObjectAtlas) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO atlas VALUES(1,?)",arrayOf(AtlasCodec.encode(atlas)))
    }

    fun reset() { writableDatabase.delete("atlas",null,null) }
}

/** One bounded snapshot keeps keyframes and object coordinates atomic, even on process death. */
internal object AtlasCodec {
    fun encode(atlas: ObjectAtlas): ByteArray = ByteArrayOutputStream().also { output ->
        DataOutputStream(output).use { out ->
            fun box(b: ObjectBox) {
                out.writeDouble(b.cx)
                out.writeDouble(b.cy)
                out.writeDouble(b.width)
                out.writeDouble(b.height)
            }
            require(atlas.keys.size<=SceneKey.LIMIT && atlas.objects.size<=ObjectAtlas.LIMIT)
            out.writeInt(1)
            out.writeInt(atlas.keys.size)
            for (key in atlas.keys) {
                val blob = key.bytes()
                out.writeInt(blob.size)
                out.write(blob)
            }
            out.writeInt(atlas.objects.size)
            for (item in atlas.objects) {
                out.writeInt(item.id)
                box(item.world)
                box(item.screen)
                out.writeUTF(item.label?.json()?.toString().orEmpty())
                out.writeUTF(item.state.name)
                out.writeInt(item.score)
                out.writeLong(item.seen)
                out.writeInt(item.views.size)
                for (view in item.views) {
                    out.writeDouble(view.zoom)
                    out.write(view.look.bytes)
                }
                out.writeInt(item.moves.size)
                for (move in item.moves) {
                    box(move.box)
                    out.writeLong(move.until)
                }
            }
        }
        require(output.size()<=1_500_000)
    }.toByteArray()

    fun decode(bytes: ByteArray): ObjectAtlas = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        fun count(max: Int) = input.readInt().also { require(it in 0..max) }
        fun box() = ObjectBox(input.readDouble(),input.readDouble(),input.readDouble(),input.readDouble()).also {
            require(abs(it.cx)<300 && abs(it.cy)<300 && it.width in .0001..3.0 && it.height in .0001..3.0)
        }
        require(input.readInt()==1)
        val keys = List(count(SceneKey.LIMIT)) {
            SceneKey.read(ByteArray(count(16384)).also { input.readFully(it) })
        }
        val objects = List(count(ObjectAtlas.LIMIT)) {
            val id = count(ObjectAtlas.LIMIT).also { require(it>0) }
            val world = box()
            val screen = box()
            val label = input.readUTF().takeIf { it.isNotEmpty() }?.let { Identity.parse(JSONObject(it)) }
            val state = WheatVisualState.valueOf(input.readUTF())
            val score = count(100)
            val time = input.readLong()
            val views = List(count(3)) {
                val zoom = input.readDouble().also { require(it in .35..3.0) }
                ViewSample(zoom,Appearance(ByteArray(Appearance.SIZE).also { input.readFully(it) }))
            }
            require(views.isNotEmpty())
            val moves = List(count(4)) { OldPosition(box(),input.readLong()) }
            RememberedObject(id,world,screen,label,state,score,time,views,moves)
        }
        require(input.available()==0 && objects.distinctBy { it.id }.size==objects.size)
        require(objects.isEmpty() || keys.isNotEmpty())
        ObjectAtlas(objects,keys)
    }
}
