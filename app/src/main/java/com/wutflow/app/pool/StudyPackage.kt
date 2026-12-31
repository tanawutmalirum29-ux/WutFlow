package com.wutflow.app.pool

import com.wutflow.app.BuildConfig
import com.wutflow.app.sha256
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/** Closed, data-only inventory. Nothing from an archive becomes a path,
 * a gesture, an executable, a transfer credential or an approval. */
internal object StudyPackage {
    const val LIMIT=8*1024*1024
    val names=listOf("manifest.json","model_weights.json","physics_profile.json","baseline_profile.json",
        "parameter_diff.json","training_summary.json","training_history.jsonl","validation_report.json",
        "test_report.json","failure_cases.jsonl","data_manifest.json","evaluation_config.json",
        "compatibility.json","README_TH.md","checksums.sha256")
    fun digest(bytes:ByteArray)=bytes.sha256()
    fun bounded(input:InputStream,limit:Int=LIMIT):ByteArray {
        val out=java.io.ByteArrayOutputStream()
        val chunk=ByteArray(8192)
        while (true) {
            val n=input.read(chunk)
            if (n<0) return out.toByteArray()
            require(out.size()+n<=limit)
            out.write(chunk,0,n)
        }
    }
    private fun lines(rows:List<JSONObject>)=rows.joinToString("\n") { it.toString() }
    private fun documents(card:StudyCard,packageId:String):Map<String,String> {
        val m=card.model
        val h=m.history
        val train=h.getJSONArray("train").objects()
        val validation=card.validation ?: JSONObject().put("status","PENDING")
        val test=card.test?.let { JSONObject(it.toString()).apply { remove("cases");remove("group_gains") } }
            ?: JSONObject().put("status","PENDING")
        val rows=validation.optJSONArray("cases")?.objects().orEmpty()
        val index=JSONArray()
        fun addIndex(row:JSONObject) {
            index.put(JSONObject().put("id",row.getString("id")).put("group",row.getString("group"))
                .put("role",row.getString("role")).put("fingerprint",row.getString("fingerprint")))
        }
        val extra=h.optJSONObject("experiments")?.optJSONArray("inputs")?.objects().orEmpty()
        (train+extra).distinctBy { it.getString("fingerprint") }.forEach(::addIndex)
        rows.forEach(::addIndex)
        card.test?.optJSONArray("cases")?.objects()?.forEach(::addIndex)
        val parent=parseModel(h.getJSONObject("source"))
        val manifest=JSONObject().put("schema",1).put("game_id","pool").put("kind","wp-lab-review")
            .put("package_id",packageId).put("model_id",m.id).put("name",m.name).put("parent",m.parent)
            .put("original",m.original.json()).put("created",h.getLong("created")).put("app",BuildConfig.VERSION_NAME)
            .put("processor","wp-lab-v1").put("files",JSONArray(names))
        val items=linkedMapOf<String,String>()
        fun add(name:String,data:Any) { items[name]=data.toString() }
        add("manifest.json",manifest)
        add("model_weights.json",JSONObject().put("type","float64").put("size",5).put("values",JSONArray(m.model.k.values())))
        add("physics_profile.json",m.model.json())
        add("baseline_profile.json",parent.json())
        add("parameter_diff.json",JSONObject().put("field","speed").put("unit","H/s").put("bounds",JSONArray(listOf(1,3)))
            .put("change",m.model.k.speed-parent.k.speed).put("method","group_mean_origin_regression")
            .put("scope","measured_centre_interval"))
        add("training_summary.json",JSONObject(h.toString()).apply { remove("train") })
        add("training_history.jsonl",lines(train))
        add("validation_report.json",validation)
        add("test_report.json",test)
        add("failure_cases.jsonl",lines(rows.filter { !it.has("candidate_error_h") ||
            it.optDouble("candidate_error_h")>it.optDouble("error_h") }))
        add("data_manifest.json",JSONObject().put("cases",index).put("train_sha256",h.getString("batch")))
        add("evaluation_config.json",LearningBatch.config())
        add("compatibility.json",JSONObject().put("schema",1).put("min_app_code",BuildConfig.VERSION_CODE)
            .put("kind","wp-lab-review").put("device_controls",false).put("official_install",false))
        add("README_TH.md","""# ${m.name}
ต้นทาง ${parent.version} • ${h.getInt("shots")} ตัวอย่าง ${h.getInt("groups")} กลุ่ม • ${h.getLong("active_ms")} ms
ปรับความเร็วจาก ${parent.k.speed} เป็น ${m.model.k.speed} H/s จากช่วงต้นสปินกลางเท่านั้น
VALIDATION ${validation.getString("status")} • TEST ${test.getString("status")}
เมื่อ TEST เป็น PENDING ยังรอทดสอบอิสระ ข้อมูลนี้ไม่ยืนยันการเลือกช็อตหรือการใช้ข้ามโต๊ะ ไม้ หรือเครื่อง
ตรวจใน checkout ด้วย python3 tools/review_wp_lab.py WP-Trained.zip โดยเปลี่ยนชื่อไฟล์ให้ตรง
แพ็กเกจตรวจส่วนตัว ไม่มีสิทธิ์ติดตั้งทับช่องทางการ""")
        add("checksums.sha256",items.entries.joinToString("\n") { it.value.studyHash()+"  "+it.key })
        return items
    }
    fun write(directory:File,card:StudyCard):File {
        check(directory.isDirectory || directory.mkdirs())
        val id=studyId()
        val tmp=File.createTempFile("wp-",".partial",directory)
        val out=File(directory,"WP-Trained-${card.model.id}-$id.zip")
        try {
            val entries=documents(card,id)
            require(entries.values.sumOf { it.toByteArray().size.toLong() }<=LIMIT)
            FileOutputStream(tmp).use { stream ->
                ZipOutputStream(stream).use { zip ->
                    for ((name,data) in entries) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(data.toByteArray())
                        zip.closeEntry()
                    }
                    zip.finish()
                    stream.fd.sync()
                }
            }
            check(read(tmp).id==card.model.id)
            Files.move(tmp.toPath(),out.toPath(),StandardCopyOption.ATOMIC_MOVE)
            return out
        } finally { tmp.delete() }
    }
    fun read(file:File):StudyModel {
        require(file.length() in 1..LIMIT.toLong())
        val docs=mutableMapOf<String,String>()
        ZipFile(file).use { zip ->
            require(zip.size()==names.size)
            var remaining=LIMIT
            for (entry in zip.entries()) {
                require(entry.name in names && entry.name !in docs && entry.size in 0..remaining.toLong())
                val raw=zip.getInputStream(entry).use { bounded(it,remaining) }
                remaining-=raw.size
                docs[entry.name]=raw.decodeToString(throwOnInvalidSequence=true)
            }
        }
        val hashes=names.dropLast(1).map { docs.getValue(it).studyHash()+"  "+it }
        require(docs.getValue("checksums.sha256").lines().sorted()==hashes.sorted())
        fun json(key:String)=JSONObject(docs.getValue("$key.json"))
        val meta=json("manifest")
        require(meta.getInt("schema")==1 && meta.getString("game_id")=="pool" &&
            meta.getString("kind")=="wp-lab-review" && meta.getString("processor")=="wp-lab-v1")
        val id=meta.getString("model_id")
        require(java.util.UUID.fromString(id).toString()==id && meta.getString("name").matches(Regex("WP Trained [0-9]{3,10}")))
        val compat=json("compatibility")
        require(compat.getInt("min_app_code") in 109..BuildConfig.VERSION_CODE && compat.getInt("schema")==1 &&
            compat.getString("kind")=="wp-lab-review" && !compat.getBoolean("device_controls") && !compat.getBoolean("official_install"))
        require(json("evaluation_config").toString()==LearningBatch.config().toString())
        require(meta.getJSONArray("files").toString()==JSONArray(names).toString())
        val model=parseModel(json("physics_profile"))
        val source=parseModel(json("baseline_profile"))
        val original=parseModel(meta.getJSONObject("original"))
        val weights=json("model_weights")
        require(weights.getString("type")=="float64" && weights.getInt("size")==5 &&
            weights.getJSONArray("values").toString()==JSONArray(model.k.values()).toString())
        val diff=json("parameter_diff")
        require(diff.getString("field")=="speed" && abs(diff.getDouble("change")-model.k.speed+source.k.speed)<.000001)
        require(model.copy(k=model.k.copy(speed=original.k.speed))==original &&
            source.copy(k=source.k.copy(speed=original.k.speed))==original && abs(source.k.speed-model.k.speed)<=LearningBatch.STEP+.000001)
        val h=json("training_summary")
        val rows=docs.getValue("training_history.jsonl").lines().map { JSONObject(it) }
        require(h.getInt("shots")==rows.size && parseModel(h.getJSONObject("source"))==source)
        require(h.getJSONObject("config").toString()==LearningBatch.config().toString())
        require(rows.map { it.getString("fingerprint") }.sorted().joinToString("/").studyHash()==h.getString("batch"))
        val manifest=json("data_manifest")
        require(manifest.getString("train_sha256")==h.getString("batch") && rows.size<=512)
        require(rows.map { it.getString("group") }.distinct().size==h.getInt("groups"))
        require(rows.all { it.optDouble("measured_pct") in 10.0..100.0 && it.optDouble("speed_h_s") in .03..10.0 })
        val index=manifest.getJSONArray("cases").objects()
        val ids=index.associateBy { it.getString("id") }
        require(ids.size==index.size)
        val extra=h.optJSONObject("experiments")?.getJSONArray("inputs")?.objects().orEmpty()
        require(extra.size<=512)
        val train=(rows+extra).distinctBy { it.getString("id") }
        require(train.size==index.count { it.getString("role")=="TRAIN" })
        fun verifyEntry(entry:JSONObject,role:String) {
            val ix=requireNotNull(ids[entry.getString("id")])
            require(entry.getString("role")==role && ix.getString("role")==role &&
                ix.getString("group")==entry.getString("group") && ix.getString("fingerprint")==entry.getString("fingerprint"))
        }
        (rows+extra).forEach { verifyEntry(it,"TRAIN") }
        val validation=json("validation_report").optJSONArray("cases")?.objects().orEmpty()
        validation.forEach { verifyEntry(it,"VALIDATION") }
        require(validation.distinctBy { it.getString("id") }.size==index.count { it.getString("role")=="VALIDATION" })
        require(!json("test_report").has("cases"))
        h.optJSONObject("experiments")?.let { comparison ->
            require(!comparison.getBoolean("control") && comparison.getString("scope")=="TRAIN_DEVELOPMENT")
            require(comparison.getString("batch")==extra.joinToString("/") { it.getString("fingerprint") }.studyHash())
            for (entry in extra) {
                val values=entry.getJSONObject("signals")
                for (name in values.keys()) {
                    val effect=StudyEffect.valueOf(name)
                    val pair=values.getJSONArray(name)
                    require(pair.length()==2 && pair.getDouble(0) in .0..1.0 && pair.getDouble(1) in effect.low..effect.high)
                }
            }
        }
        h.optDouble("experimental_bend").takeIf { h.has("experimental_bend") }?.let {
            require(it in -.6.. .6 && it==StudyCurve.bend(rows,model.k.speed))
        }
        require(index.distinctBy { it.getString("fingerprint") }.size==index.size &&
            index.groupBy { it.getString("group") }.values.all { g->g.distinctBy { it.getString("role") }.size==1 })
        require(LearningBatch.fit(rows,source)==model.k.speed)
        return StudyModel(id,meta.getString("name"),model,meta.getString("parent"),original,h.put("train",JSONArray(rows)))
    }
}
