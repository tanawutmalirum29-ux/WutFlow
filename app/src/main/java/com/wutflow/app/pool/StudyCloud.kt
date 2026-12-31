package com.wutflow.app.pool

import android.database.sqlite.SQLiteDatabase
import com.wutflow.app.sha256
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

internal data class StudyUpload(val owner:String,val purpose:String,val id:String,val file:File,val hash:String,
    val status:String,val error:String?,val receipt:String?)

/** A WP capability is supplied by the owner and lives in RAM only. Queue
 * entries are durable. There is no default account or video fallback. */
internal object StudyCloud {
    private const val BASE="https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/v1/wp-lab/"
    private class Access(val token:String,val owner:String)
    @Volatile private var access:Access?=null
    val owner get()=access?.owner
    private fun connection(path:String,token:String)= (URL(BASE+path).openConnection() as HttpURLConnection).apply {
        connectTimeout=8000
        readTimeout=20000
        instanceFollowRedirects=false
        useCaches=false
        setRequestProperty("Authorization","Bearer $token")
    }
    fun connect(token:String) {
        require(token.matches(Regex("[a-zA-Z0-9_-]{32,180}")))
        val conn=connection("session",token)
        try {
            check(conn.responseCode==200)
            val data=JSONObject(conn.inputStream.use { StudyPackage.bounded(it,4096) }.decodeToString())
            val id=data.getString("owner")
            require(java.util.UUID.fromString(id).toString()==id)
            access=Access(token,id)
        } finally { conn.disconnect() }
    }
    fun list(db:SQLiteDatabase):List<StudyUpload> {
        val user=owner ?: return emptyList()
        return db.rawQuery("""SELECT purpose,id,file,digest,status,error,receipt FROM sl_queue
            WHERE owner=? ORDER BY updated DESC""",arrayOf(user)).use { c ->
            buildList { while (c.moveToNext()) add(StudyUpload(user,c.getString(0),c.getString(1),File(c.getString(2)),
                c.getString(3),c.getString(4),c.getString(5),c.getString(6))) }
        }
    }
    fun disconnect(db:SQLiteDatabase) {
        val user=owner
        access=null
        if (user!=null) db.execSQL("DELETE FROM sl_pointer WHERE name=?",arrayOf("auto-$user"))
        if (user!=null) db.execSQL("UPDATE sl_queue SET status='CANCELLED' WHERE owner=? AND status!='STORED'",arrayOf(user))
    }
    fun enqueue(db:SQLiteDatabase,file:File,purpose:String,id:String):StudyUpload {
        val user=requireNotNull(owner)
        require(purpose in listOf("backup","proposal") && java.util.UUID.fromString(id).toString()==id)
        StudyPackage.read(file)
        val hash=file.readBytes().sha256()
        db.execSQL("""INSERT OR IGNORE INTO sl_queue(owner,purpose,id,file,digest,status,updated)
            VALUES(?,?,?,?,?,'PENDING',?)""",arrayOf(user,purpose,id,file.absolutePath,hash,System.currentTimeMillis()))
        db.execSQL("""UPDATE sl_queue SET status='PENDING' WHERE owner=? AND purpose=? AND id=?
            AND digest=? AND status='CANCELLED'""",arrayOf(user,purpose,id,hash))
        return list(db).single { it.purpose==purpose && it.id==id && it.hash==hash }
    }
    fun cancel(db:SQLiteDatabase,item:StudyUpload) {
        require(item.owner==owner)
        db.execSQL("UPDATE sl_queue SET status='CANCELLED' WHERE owner=? AND purpose=? AND id=? AND status!='STORED'",
            arrayOf(item.owner,item.purpose,item.id))
    }
    fun send(db:SQLiteDatabase,item:StudyUpload) {
        val auth=requireNotNull(access)
        require(auth.owner==item.owner)
        if (item.status=="STORED") return
        val conn=connection(item.purpose+"/"+item.id,auth.token)
        var status="PENDING"
        var reason:String?="เครือข่ายหรือใบรับไม่สมบูรณ์ • ส่งซ้ำได้"
        var receipt:String?=null
        try {
            val data=item.file.inputStream().use { StudyPackage.bounded(it) }
            if (data.sha256()!=item.hash) { reason="ไฟล์ไม่ตรงแฮช • ส่งออกใหม่"; return }
            conn.requestMethod="PUT"
            conn.setRequestProperty("X-WP-Owner",auth.owner)
            conn.setRequestProperty("X-WP-SHA256",item.hash)
            conn.setRequestProperty("Content-Type",if (item.purpose=="numeric") "application/json" else "application/zip")
            conn.doOutput=true
            conn.setFixedLengthStreamingMode(data.size)
            if (access!==auth || list(db).none { it.id==item.id && it.purpose==item.purpose && it.status in setOf("PENDING","QUEUED") }) return
            conn.outputStream.use { it.write(data) }
            val code=conn.responseCode
            if (code!=200 && code!=202) { reason="HTTP $code • ตรวจสิทธิ์และเครือข่าย";return }
            val r=JSONObject(conn.inputStream.use { StudyPackage.bounded(it,4096) }.decodeToString())
            require(r.getString("id")==item.id && r.getString("sha256")==item.hash && r.getString("owner")==auth.owner &&
                r.getString("purpose")==item.purpose && r.getLong("stored_ms")>0 && r.getInt("schema")==1)
            val expected=if (code==200) "STORED" else "QUEUED"
            require(r.getString("status")==expected)
            receipt=r.toString()
            status=expected
            reason=if (code==200) null else "รอลงทะเบียนคิวส่วนตัว • ลองส่งซ้ำ"
        } catch (_:Exception) {
            // A server may already have accepted the bytes. Keep the exact ID.
        } finally {
            conn.disconnect()
            db.execSQL("""UPDATE sl_queue SET status=?,error=?,receipt=?,updated=? WHERE owner=? AND purpose=? AND id=?
                AND status IN ('PENDING','QUEUED')""",arrayOf<Any?>(status,reason,receipt,System.currentTimeMillis(),item.owner,item.purpose,item.id))
        }
    }
    fun download(id:String,out:File) {
        require(java.util.UUID.fromString(id).toString()==id)
        val auth=requireNotNull(access)
        val conn=connection("backup/$id",auth.token)
        try {
            require(conn.responseCode==200 && access===auth)
            val bytes=conn.inputStream.use { StudyPackage.bounded(it) }
            require(bytes.sha256()==conn.getHeaderField("X-WP-SHA256"))
            FileOutputStream(out).use { it.write(bytes);it.fd.sync() }
        } finally { conn.disconnect() }
    }
}
