package com.wutflow.app.block

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import android.widget.LinearLayout
import com.wutflow.app.OverlayPanelViews
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private, owner-scoped WB queue. No network defaults. A confirmed local
 * shape is the only caller input; failed sync never deletes original evidence. */
internal object WbCloudQueue {
    private const val BASE="https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/v1/wb/"
    private const val ALIAS="wutflow.wb.cloud.v1"
    private const val JOB=924081
    private const val MAX=48*1024
    private val io=Executors.newSingleThreadExecutor()
    private val scheduled=java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var pairingError:String?=null
        private set
    private val hash=Regex("[a-f0-9]{64}")
    private val uuid=Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val tokenPattern=Regex("[A-Za-z0-9_-]{32,180}")
    private data class Access(val owner:String,val token:String)
    private fun prefs(c:Context)=c.getSharedPreferences("wb-cloud-v1",Context.MODE_PRIVATE)
    private fun scheduler(c:Context)=c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun key(generate:Boolean):SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        check(generate)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun encrypt(token:String):String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key(true))
        return Base64.encodeToString(cipher.iv+cipher.doFinal(token.toByteArray()),Base64.NO_WRAP)
    }
    private fun access(c:Context):Access?=runCatching {
        val p=prefs(c)
        if(!p.getBoolean("enabled",false))return null
        val owner=p.getString("owner",null)?:return null
        require(uuid.matches(owner))
        val blob=Base64.decode(p.getString("capability",null)?:return null,Base64.NO_WRAP)
        require(blob.size>28)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,blob.copyOfRange(0,12)))
        val token=cipher.doFinal(blob.copyOfRange(12,blob.size)).decodeToString()
        require(tokenPattern.matches(token));Access(owner,token)
    }.getOrNull()
    private fun connection(path:String,token:String)= (URL(BASE+path).openConnection() as HttpURLConnection).apply {
        connectTimeout=8000;readTimeout=12000;instanceFollowRedirects=false;useCaches=false
        setRequestProperty("Authorization","Bearer $token")
    }
    private fun bounded(conn:HttpURLConnection,max:Int=120000):JSONObject {
        val bytes=conn.inputStream.use{input->
            val dst=ByteArrayOutputStream();val b=ByteArray(8192)
            while(true){val n=input.read(b);if(n<0)break;check(dst.size()+n<=max);dst.write(b,0,n)}
            dst.toByteArray()
        }
        return JSONObject(bytes.decodeToString())
    }
    private fun authorized(c:Context,a:Access)=access(c)==a
    private fun dir(c:Context,owner:String)=File(c.filesDir,"wb-cloud/$owner").apply{mkdirs()}
    private fun write(file:File,bytes:ByteArray){
        val atom=AtomicFile(file);val stream=atom.startWrite()
        try{stream.write(bytes);atom.finishWrite(stream)}catch(e:Exception){atom.failWrite(stream);throw e}
    }
    fun connect(c:Context,token:String,complete:(Boolean)->Unit){
        val app=c.applicationContext
        io.execute{
            pairingError=null
            val good=runCatching{
                require(tokenPattern.matches(token))
                val conn=connection("session",token)
                try{
                    check(conn.responseCode==200);val data=bounded(conn,4096)
                    val owner=data.getString("owner");require(uuid.matches(owner))
                    // Local confirmation exports belong to the first paired principal.
                    // Disconnect revokes the capability but never releases this binding.
                    if(!WbCloudQueuePolicy.canBind(prefs(app).getString("owner",null),owner)){
                        pairingError="บัญชี WB ไม่ตรงกับบัญชีที่ผูกไว้ • ไม่ส่งข้อมูลเดิม"
                        error("owner_mismatch")
                    }
                    val scopes=data.getJSONArray("scopes")
                    require((0 until scopes.length()).map{scopes.getString(it)}.containsAll(listOf("read","write")))
                    val canObserve=(0 until scopes.length()).map{scopes.getString(it)}.containsAll(listOf("observations_read","observations_write"))
                    check(prefs(app).edit().putString("owner",owner).putString("capability",encrypt(token))
                        .putBoolean("observations_enabled",canObserve).putBoolean("observation_evidence_enabled",canObserve)
                        .putBoolean("models_read",(0 until scopes.length()).any{scopes.getString(it)=="models_read"})
                        .putBoolean("datasets_read",(0 until scopes.length()).any{scopes.getString(it)=="datasets_read"})
                        .putBoolean("enabled",true).putString("status","เชื่อม Cloud แล้ว").commit())
                }finally{conn.disconnect()}
                true
            }.getOrDefault(false)
            if(good)reconcileConfirmed(app)
            android.os.Handler(android.os.Looper.getMainLooper()).post{complete(good)}
        }
    }
    fun disconnect(c:Context){
        prefs(c).edit().putBoolean("enabled",false).putBoolean("observations_enabled",false).putBoolean("observation_evidence_enabled",false).putBoolean("models_read",false).putBoolean("datasets_read",false).remove("capability").putString("status","หยุดซิงก์ Cloud").apply()
        scheduler(c).cancel(JOB)
    }
    private fun cropForCloud(bytes:ByteArray):ByteArray?=runCatching {
        if(bytes.size in 45..MAX)return bytes
        require(bytes.size<=2*1024*1024)
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outWidth in 8..1024&&bounds.outHeight in 8..1024)
        val source=BitmapFactory.decodeByteArray(bytes,0,bytes.size)?:return null
        try{
            // Keep actual cropped evidence, not a synthetic mask render.
            for(limit in listOf(256,192,128,96)){
                val factor=minOf(1.0,limit.toDouble()/maxOf(source.width,source.height))
                val scaled=Bitmap.createScaledBitmap(source,(source.width*factor).toInt().coerceAtLeast(8),(source.height*factor).toInt().coerceAtLeast(8),true)
                val out=ByteArrayOutputStream()
                try{check(scaled.compress(Bitmap.CompressFormat.PNG,100,out))}finally{if(scaled!==source)scaled.recycle()}
                if(out.size()<=MAX)return out.toByteArray()
            }
            null
        }finally{source.recycle()}
    }.getOrNull()
    /** Repairs the gap between atomic local confirmation and cloud enqueue
     * after a crash or first opt-in. No game frames or pending masks leave the device. */
    fun reconcileConfirmed(c:Context){
        val app=c.applicationContext
        io.execute{
            val owner=access(app)?:return@execute
            for(item in WbShapeRegistryStore.allConfirmedExports(app)){
                if(!authorized(app,owner))break
                val data=runCatching{item.crop.readBytes()}.getOrNull()?:continue
                enqueue(app,item.packageId,item.record.shape.serial,data)
            }
            kick(app)
        }
    }
    /** Called after durable owner-confirmation only. Copies input before async
     * job. Re-enqueue of previously confirmed local records is idempotent. */
    fun enqueue(c:Context,profile:String,mask:String,cropPng:ByteArray){
        val app=c.applicationContext
        val a=access(app)?:return
        val copy=cropPng.copyOf()
        io.execute{
            if(!authorized(app,a))return@execute
            runCatching{
                require(WbGeometry.packageAllowed(profile))
                require(mask.length in 1..71 && mask.all{it in "01/"})
                val id=sha((profile+"\u0000"+mask).toByteArray())
                val folder=dir(app,a.owner)
                if(File(folder,"$id.receipt").isFile||File(folder,"$id.json").isFile)return@runCatching
                val png=cropForCloud(copy)?:error("crop")
                val json=JSONObject().put("schema",1).put("game_id","wb").put("profile",profile).put("mask",mask)
                    .put("status","confirmed").put("crop_png",Base64.encodeToString(png,Base64.NO_WRAP))
                    .put("crop_sha256",sha(png))
                write(File(folder,"$id.json"),json.toString().toByteArray())
            }.onFailure{prefs(app).edit().putString("status","เก็บต้นฉบับในเครื่อง • ยังส่งภาพไม่ได้").apply()}
            kick(app)
        }
    }
    /** Exact immutable controller record; caller retains source until durable
     * receipt. New scope must have been explicitly opted into on setup. */
    fun enqueueObservation(c:Context,id:String,payload:ByteArray){
        val app=c.applicationContext;val a=access(app)?:return
        if(!prefs(app).getBoolean("observations_enabled",false)||!hash.matches(id)||payload.size !in 1..4096||sha(payload)!=id)return
        val copy=payload.copyOf()
        io.execute{
            if(!authorized(app,a)||!prefs(app).getBoolean("observations_enabled",false))return@execute
            runCatching{
                val folder=File(dir(app,a.owner),"observations").apply{mkdirs()}
                val file=File(folder,"$id.json")
                if(!file.exists()&&!File(folder,"$id.receipt").exists())write(file,copy)
            }.onFailure{prefs(app).edit().putString("observation_status","ส่งข้อมูลไม่ได้ • เก็บต้นฉบับในเครื่อง").apply()}
            kick(app)
        }
    }
    fun observationAcknowledged(c:Context,id:String):Boolean {
        if(!hash.matches(id))return false
        val a=access(c)?:return false
        return runCatching{
            val file=File(dir(c,a.owner),"observations/$id.receipt")
            val receipt=JSONObject(file.readText())
            receipt.getString("id")==id&&receipt.getString("owner")==a.owner&&
                receipt.getString("review_status")=="candidate"&&!receipt.getBoolean("verified")
        }.getOrDefault(false)
    }
    private val evidenceName=Regex("[a-f0-9]{64}\\.(before|after|capture|ui)\\.[a-f0-9]{64}\\.png")
    private fun evidenceFileName(id:String,part:String,digest:String):String? {
        if(!hash.matches(id)||!hash.matches(digest)||part !in listOf("before","after","capture","ui"))return null
        return "$id.$part.$digest.png"
    }
    /** Cropped PNG already retained by controller and hashed into exact parent
     * candidate. Do not resize, modify or generate evidence here. */
    fun enqueueObservationEvidence(c:Context,id:String,part:String,bytes:ByteArray){
        val app=c.applicationContext;val a=access(app)?:return
        if(!prefs(app).getBoolean("observation_evidence_enabled",false)||bytes.size !in 45..65536)return
        val digest=sha(bytes);val name=evidenceFileName(id,part,digest)?:return
        val copy=bytes.copyOf()
        io.execute{
            if(!authorized(app,a)||!prefs(app).getBoolean("observation_evidence_enabled",false))return@execute
            runCatching{
                val folder=File(dir(app,a.owner),"observation-evidence").apply{mkdirs()}
                val file=File(folder,name)
                if(!file.exists()&&!File(folder,"$name.receipt").exists())write(file,copy)
            }.onFailure{prefs(app).edit().putString("evidence_status","ส่งภาพทดลองไม่ได้ • เก็บต้นฉบับ").apply()}
            kick(app)
        }
    }
    fun observationEvidenceAcknowledged(c:Context,id:String,part:String,sha:String):Boolean {
        val name=evidenceFileName(id,part,sha)?:return false
        val a=access(c)?:return false
        return runCatching{
            val receipt=JSONObject(File(dir(c,a.owner),"observation-evidence/$name.receipt").readText())
            receipt.getString("id")==id&&receipt.getString("role")==part&&receipt.getString("owner")==a.owner&&
                receipt.getString("crop_sha256")==sha&&receipt.getString("review_status")=="candidate"&&!receipt.getBoolean("verified")
        }.getOrDefault(false)
    }
    /** Artifact reader runs off the UI thread and only with opted-in,
     * currently bound owner scope. Do not persist/log the callback token. */
    fun canRefreshKnowledge(c:Context)=prefs(c).getBoolean("enabled",false)&&prefs(c).getBoolean("datasets_read",false)
    fun withModelAccess(c:Context,action:(String)->Unit)=withArtifactAccess(c,"models_read",action)
    fun withDatasetAccess(c:Context,action:(String)->Unit)=withArtifactAccess(c,"datasets_read",action)
    private fun withArtifactAccess(c:Context,scope:String,action:(String)->Unit){
        val app=c.applicationContext;val a=access(app)?:return
        if(!prefs(app).getBoolean(scope,false))return
        io.execute{
            if(authorized(app,a)&&prefs(app).getBoolean(scope,false))runCatching{action(a.token)}
        }
    }
    fun kick(c:Context){
        val app=c.applicationContext
        if(!prefs(app).getBoolean("enabled",false))return
        if(scheduler(app).getPendingJob(JOB)==null)scheduler(app).schedule(JobInfo.Builder(JOB,ComponentName(app,WbCloudJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setPeriodic(15*60*1000L).build())
        // One foreground immediate attempt, periodic job handles restart and outages.
        if(scheduled.compareAndSet(false,true))io.execute{try{sync(app)}finally{scheduled.set(false)}}
    }
    internal fun runJob(c:Context,done:()->Unit){io.execute{try{sync(c.applicationContext)}finally{done()}}}
    private fun sync(c:Context){
        val a=access(c)?:return
        val folder=dir(c,a.owner)
        val queue=folder.listFiles()?.filter{file->
            WbCloudQueuePolicy.canSend(file.name,File(folder,file.nameWithoutExtension+".receipt").exists(),
                File(folder,file.nameWithoutExtension+".blocked").exists())
        }?.sortedBy{it.name}.orEmpty()
        var sent=0
        var status="Cloud พร้อม"
        for(file in queue.take(16)){
            if(!authorized(c,a))return
            val id=file.nameWithoutExtension;val conn=connection("shapes",a.token)
            try{
                check(file.length() in 1..(68*1024L))
                conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json")
                conn.setRequestProperty("Idempotency-Key",id)
                conn.outputStream.use{it.write(file.readBytes())}
                when(conn.responseCode){
                    200->{
                        val receipt=bounded(conn,4096)
                        check(receipt.getString("id")==id&&receipt.getString("owner")==a.owner&&receipt.getString("status")=="confirmed")
                        check(!receipt.getBoolean("verified"))
                        write(File(folder,"$id.receipt"),receipt.toString().toByteArray());sent++
                    }
                    429->{status="Cloud เต็ม • เก็บในเครื่องและรอลองใหม่";break}
                    401,403->{status="Cloud ต้องเชื่อมสิทธิ์ใหม่ • ข้อมูลยังอยู่";break}
                    400,409->{
                        // Permanent validation/conflict errors are isolated; the
                        // original JSON and confirmed local evidence stay intact.
                        val marker=JSONObject().put("schema",1).put("id",id)
                            .put("http_status",conn.responseCode).put("blocked_ms",System.currentTimeMillis())
                        write(File(folder,"$id.blocked"),marker.toString().toByteArray())
                        status="บางข้อมูลต้องตรวจสอบ • เก็บในเครื่อง"
                    }
                    else->{status="Cloud ยังไม่พร้อม • รอลองใหม่";break}
                }
            }catch(_:Exception){status="เครือข่ายขัดข้อง • ข้อมูลยังอยู่";break}
            finally{conn.disconnect()}
        }
        if(authorized(c,a)){
            syncObservations(c,a)
            syncObservationEvidence(c,a)
            prefs(c).edit().putString("status",status).apply()
            val last=prefs(c).getLong("download_${a.owner}",0L)
            if(sent>0 || System.currentTimeMillis()-last>6*60*60*1000L)runCatching{
                download(c,a,folder)
                if(authorized(c,a))prefs(c).edit().putLong("download_${a.owner}",System.currentTimeMillis()).apply()
            }
        }
    }
    private fun syncObservations(c:Context,a:Access){
        if(!prefs(c).getBoolean("observations_enabled",false))return
        val folder=File(dir(c,a.owner),"observations").apply{mkdirs()}
        val files=folder.listFiles()?.filter{file->
            WbCloudQueuePolicy.canSend(file.name,File(folder,file.nameWithoutExtension+".receipt").exists(),
                File(folder,file.nameWithoutExtension+".blocked").exists())
        }?.sortedBy{it.name}.orEmpty()
        var status="ข้อมูลทดลอง Cloud พร้อม"
        for(file in files.take(16)){
            if(!authorized(c,a)||!prefs(c).getBoolean("observations_enabled",false))return
            val id=file.nameWithoutExtension
            val conn=connection("observations",a.token)
            try{
                check(file.length() in 1..4096L)
                val raw=file.readBytes();check(sha(raw)==id)
                conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","application/json")
                conn.setRequestProperty("Idempotency-Key",id)
                conn.outputStream.use{it.write(raw)}
                when(conn.responseCode){
                    200->{
                        val receipt=bounded(conn,4096)
                        check(receipt.getString("id")==id&&receipt.getString("owner")==a.owner&&
                            receipt.getString("review_status")=="candidate"&&!receipt.getBoolean("verified"))
                        write(File(folder,"$id.receipt"),receipt.toString().toByteArray())
                    }
                    400,409->{
                        val marker=JSONObject().put("schema",1).put("id",id).put("http_status",conn.responseCode)
                        write(File(folder,"$id.blocked"),marker.toString().toByteArray())
                        status="บางข้อมูลทดลองต้องตรวจสอบ • เก็บต้นฉบับ"
                    }
                    429->{status="Cloud ข้อมูลทดลองเต็ม • เก็บต้นฉบับในเครื่อง";break}
                    401,403->{status="Cloud ข้อมูลทดลองต้องเชื่อมสิทธิ์ใหม่";break}
                    else->{status="Cloud ข้อมูลทดลองยังไม่พร้อม";break}
                }
            }catch(_:Exception){status="ส่งข้อมูลทดลองไม่ได้ • รอลองใหม่";break}
            finally{conn.disconnect()}
        }
        if(authorized(c,a))prefs(c).edit().putString("observation_status",status).apply()
    }
    private fun syncObservationEvidence(c:Context,a:Access){
        if(!prefs(c).getBoolean("observation_evidence_enabled",false))return
        val root=dir(c,a.owner);val folder=File(root,"observation-evidence").apply{mkdirs()}
        val files=folder.listFiles()?.filter{file->
            evidenceName.matches(file.name)&&!File(folder,file.name+".receipt").exists()&&
                !File(folder,file.name+".blocked").exists()&&File(root,"observations/"+file.name.substringBefore('.')+".receipt").exists()
        }?.sortedBy{it.name}.orEmpty()
        var status="ภาพหลักฐาน Cloud พร้อม"
        for(file in files.take(16)){
            if(!authorized(c,a)||!prefs(c).getBoolean("observation_evidence_enabled",false))return
            val (id,part,digest)=file.name.split('.')
            val conn=connection("observations/$id/evidence/$part",a.token)
            try {
                check(file.length() in 45..65536L)
                val bytes=file.readBytes();check(sha(bytes)==digest)
                conn.requestMethod="POST";conn.doOutput=true;conn.setRequestProperty("Content-Type","image/png")
                conn.setRequestProperty("Idempotency-Key",digest)
                conn.outputStream.use{it.write(bytes)}
                when(conn.responseCode){
                    200->{
                        val receipt=bounded(conn,4096)
                        check(receipt.getString("id")==id&&receipt.getString("role")==part&&
                            receipt.getString("owner")==a.owner&&receipt.getString("crop_sha256")==digest&&
                            receipt.getString("review_status")=="candidate"&&!receipt.getBoolean("verified"))
                        write(File(folder,file.name+".receipt"),receipt.toString().toByteArray())
                    }
                    400,404,409->{
                        val marker=JSONObject().put("schema",1).put("id",id).put("role",part).put("http_status",conn.responseCode)
                        write(File(folder,file.name+".blocked"),marker.toString().toByteArray())
                        status="บางภาพหลักฐานต้องตรวจสอบ • เก็บต้นฉบับ"
                    }
                    429->{status="Cloud ภาพหลักฐานเต็ม • เก็บต้นฉบับในเครื่อง";break}
                    401,403->{status="Cloud ภาพหลักฐานต้องเชื่อมสิทธิ์ใหม่";break}
                    else->{status="Cloud ภาพหลักฐานยังไม่พร้อม";break}
                }
            }catch(_:Exception){status="ส่งภาพหลักฐานไม่ได้ • รอลองใหม่";break}
            finally{conn.disconnect()}
        }
        if(authorized(c,a))prefs(c).edit().putString("evidence_status",status).apply()
    }
    private fun registryMask(item:JSONObject,profile:String?=null):String?=runCatching{
        val p=item.getString("profile")
        require(WbGeometry.packageAllowed(p))
        if(profile!=null && p!=profile)return null
        val mask=item.getString("mask")
        require(WbShapeMask.parse(mask.split('/'))?.serial==mask)
        require(item.getString("id")==sha((p+"\u0000"+mask).toByteArray()))
        require(item.getString("status")=="confirmed" && !item.getBoolean("verified") &&
            item.getString("provenance")=="owner_confirmed" && hash.matches(item.getString("crop_sha256")))
        mask
    }.getOrNull()
    /** Read only owner-scoped, verified-identity metadata already downloaded
     * from Cloudflare. It is recognition knowledge, not a local evidence crop or
     * field-verified rule; never manufacture a local confirmation. */
    fun knownConfirmedMasks(c:Context,profile:String):Set<String> = runCatching{
        val a=access(c)?:return emptySet()
        val bytes=AtomicFile(File(dir(c,a.owner),"registry.json")).readFully()
        require(bytes.size in 2..512_000)
        val all=org.json.JSONArray(bytes.decodeToString())
        require(all.length()<=256)
        (0 until all.length()).mapNotNull{registryMask(all.getJSONObject(it),profile)}.toSet()
    }.getOrDefault(emptySet())
    private fun download(c:Context,a:Access,folder:File){
        var after="";val all=org.json.JSONArray()
        repeat(9){
            if(!authorized(c,a))return
            val conn=connection("shapes"+if(after.isEmpty())"" else "?after=$after",a.token)
            val data=try{check(conn.responseCode==200);bounded(conn)}finally{conn.disconnect()}
            check(data.getString("owner")==a.owner&&data.getInt("schema")==1)
            val part=data.getJSONArray("items")
            for(i in 0 until part.length()){val item=part.getJSONObject(i)
                require(registryMask(item)!=null)
                all.put(item)}
            if(data.isNull("next")){
                if(authorized(c,a))write(File(folder,"registry.json"),all.toString().toByteArray())
                return
            }
            val next=data.getString("next");require(hash.matches(next)&&next>after);after=next
        }
    }
    fun retryBlocked(c:Context,done:()->Unit={}){
        val app=c.applicationContext;val a=access(app)?:return
        io.execute{
            if(authorized(app,a)){
                val root=dir(app,a.owner)
                for(folder in listOf(root,File(root,"observations"),File(root,"observation-evidence")))folder.listFiles()?.filter{it.extension=="blocked"&&(hash.matches(it.nameWithoutExtension)||evidenceName.matches(it.nameWithoutExtension))}
                    ?.forEach{AtomicFile(it).delete()}
                kick(app)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post{done()}
        }
    }
    fun status(c:Context):String {
        val a=access(c)?:return "Cloud ปิด • ข้อมูลในเครื่องไม่หาย"
        val folder=dir(c,a.owner);val files=folder.listFiles().orEmpty()
        val stored=files.count{it.extension=="receipt"}
        val blocked=files.count{it.extension=="blocked"&&hash.matches(it.nameWithoutExtension)&&File(folder,it.nameWithoutExtension+".json").exists()}
        val pending=files.count{WbCloudQueuePolicy.canSend(it.name,File(folder,it.nameWithoutExtension+".receipt").exists(),File(folder,it.nameWithoutExtension+".blocked").exists())}
        val obs=File(folder,"observations").listFiles().orEmpty()
        val obsStored=obs.count{it.extension=="receipt"}
        val obsPending=obs.count{it.extension=="json"&&hash.matches(it.nameWithoutExtension)&&!File(it.parentFile,it.nameWithoutExtension+".receipt").exists()&&!File(it.parentFile,it.nameWithoutExtension+".blocked").exists()}
        val obsBlocked=obs.count{it.extension=="blocked"}
        val evidence=File(folder,"observation-evidence").listFiles().orEmpty()
        val evStored=evidence.count{it.extension=="receipt"}
        val evBlocked=evidence.count{it.extension=="blocked"}
        val evPending=evidence.count{evidenceName.matches(it.name)&&!File(it.parentFile,it.name+".receipt").exists()&&!File(it.parentFile,it.name+".blocked").exists()}
        return "${prefs(c).getString("status","Cloud พร้อม")} • รูปร่างส่งแล้ว $stored • รอ $pending • ต้องตรวจ $blocked\n"+
            "${prefs(c).getString("observation_status","ข้อมูลทดลองยังไม่ได้เปิดสิทธิ์")} • ส่ง $obsStored • รอ $obsPending • ต้องตรวจ $obsBlocked\n"+
            "${prefs(c).getString("evidence_status","ภาพหลักฐาน Cloud ยังไม่ได้เปิดสิทธิ์")} • ส่ง $evStored • รอ $evPending • ต้องตรวจ $evBlocked"
    }
    fun controls(c:Context,ui:OverlayPanelViews,refresh:()->Unit)=LinearLayout(c).apply{
        orientation=LinearLayout.VERTICAL
        addView(ui.note(status(c)))
        addView(ui.button("ตั้งค่า Cloud WB",OverlayPanelViews.SURFACE){
            c.startActivity(Intent(c,WbCloudSetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        })
    }
}
class WbCloudJob:JobService(){
    override fun onStartJob(params:JobParameters):Boolean{
        WbCloudQueue.runJob(this){android.os.Handler(mainLooper).post{jobFinished(params,false)}};return true
    }
    override fun onStopJob(params:JobParameters)=true
}
