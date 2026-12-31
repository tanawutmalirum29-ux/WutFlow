package com.wutflow.app.pool

import android.graphics.Bitmap
import com.wutflow.app.BuildConfig
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Worker thread only. The table crop and trajectories live in a private
 * table outside the transfer queue. A crash leaves a pending prediction
 * unscored. Only observations can update the cumulative statistics. */
internal class PoolLabStore(private val store:PoolStore):PoolAutoDataset {
    private val db get()=store.writableDatabase
    private fun schema() {
        db.execSQL("""CREATE TABLE IF NOT EXISTS lab_trials (
            id TEXT UNIQUE NOT NULL, created INTEGER NOT NULL, photo BLOB NOT NULL,
            hypothesis TEXT NOT NULL, outcome TEXT)""")
    }
    override fun memory():PoolExperiment {
        schema()
        val state=db.rawQuery("SELECT value FROM state WHERE name='lab-memory-v1'",null).use {
            if (it.moveToFirst()) JSONObject(it.getString(0)) else JSONObject()
        }
        return PoolExperiment(state)
    }
    override fun saveCueMemory(memory:PoolExperiment) {
        db.execSQL("INSERT OR REPLACE INTO state(name,value) VALUES('lab-memory-v1',?)",arrayOf(memory.state.toString()))
    }
    override fun begin(trial:LabTrial,pixels:Pixels) {
        val b=trial.plan.frame.table
        val image=Bitmap.createBitmap(pixels.rgb,b.t*pixels.w+b.l,pixels.w,b.w,b.h,Bitmap.Config.ARGB_8888)
        val photo=ByteArrayOutputStream().use {
            try { check(image.compress(Bitmap.CompressFormat.JPEG,82,it));it.toByteArray() }
            finally { image.recycle() }
        }
        val before=trial.before().put("app_version",BuildConfig.VERSION_NAME)
        db.execSQL("INSERT INTO lab_trials(id,created,photo,hypothesis) VALUES(?,?,?,?)",
            arrayOf(trial.id,System.currentTimeMillis(),photo,before.toString()))
        db.execSQL("DELETE FROM lab_trials WHERE rowid NOT IN (SELECT rowid FROM lab_trials ORDER BY rowid DESC LIMIT 100)")
    }
    override fun finish(trial:LabTrial,actual:JSONObject?,result:LabResult,memory:PoolExperiment) {
        db.beginTransaction()
        try {
            val updated=db.compileStatement("UPDATE lab_trials SET outcome=? WHERE id=? AND outcome IS NULL").use {
                it.bindString(1,trial.after(actual,result).toString())
                it.bindString(2,trial.id)
                it.executeUpdateDelete()
            }
            check(updated==1)
            saveCueMemory(memory)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
}
