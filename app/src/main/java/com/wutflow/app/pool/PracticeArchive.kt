package com.wutflow.app.pool

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Additive, lazy table for both existing v3 databases and clean installs.
 * Keep transitions and two rolling copies. Never deserialize touch commands. */
internal class PracticeArchive(private val db:SQLiteDatabase,original:Model) {
    private val source=original.json().toString().studyHash()
    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS sl_practice(seq INTEGER PRIMARY KEY AUTOINCREMENT,
            source TEXT NOT NULL, run TEXT NOT NULL, action TEXT UNIQUE, event TEXT NOT NULL,
            snapshot TEXT NOT NULL, digest TEXT NOT NULL, bytes INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS sl_practice_source ON sl_practice(source,seq)")
    }

    fun latest():PracticeLoop?=db.rawQuery("""SELECT snapshot,digest,run,event FROM sl_practice
        WHERE source=? ORDER BY seq DESC""",arrayOf(source)).use { c ->
        while (c.moveToNext()) {
            val raw=c.getString(0)
            if (digest(c.getString(2),c.getString(3),raw)!=c.getString(1)) continue
            val loop=runCatching { PracticeLoop.read(JSONObject(raw)) }.getOrNull() ?: continue
            return loop
        }
        null
    }
    private fun digest(run:String,event:String,raw:String)="$source/$run/$event/$raw".studyHash()

    fun save(run:String,state:PracticeLoop,event:String,action:String?=null) {
        check(db.inTransaction())
        val raw=state.json().toString()
        val bytes=raw.toByteArray().size
        require(bytes<=64*1024)
        db.execSQL("INSERT INTO sl_practice(source,run,action,event,snapshot,digest,bytes) VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any?>(source,run,action,event,raw,digest(run,event,raw),bytes))
        if (event=="SHOT" || event=="SWIPE") db.execSQL("""DELETE FROM sl_practice WHERE source=? AND event=?
            AND seq NOT IN (SELECT seq FROM sl_practice WHERE source=? AND event=? ORDER BY seq DESC LIMIT 2)""",
            arrayOf(source,event,source,event))
    }
}
