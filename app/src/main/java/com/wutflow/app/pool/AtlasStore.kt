package com.wutflow.app.pool

import android.content.Context
import com.wutflow.app.limited
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import org.json.JSONObject

/** The public key is already pinned by WP. The signed WPAS header binds
 * schema, revision, physics code, model version, coefficients and row count.
 * The discovery file alone never authenticates or activates any bytes. */
internal object AtlasRelease {
    const val MAX_PACKAGE=ShotAtlas.MAX_BYTES+260
    private val domain="WutFlow/WP/ShotAtlas/v1\n".encodeToByteArray()

    fun discover(raw:ByteArray,model:Model,current:Int):Int? {
        require(raw.size in 1..4096)
        val index=JSONObject(raw.decodeToString())
        require(index.getString("game_id")=="pool" && index.getString("kind")=="wp-shot-atlas" &&
            index.get("schema")==ShotAtlas.SCHEMA)
        val versions=index.getJSONObject("revisions").optJSONObject(ShotAtlas.DYNAMICS) ?: return null
        if (!versions.has(model.version)) return null
        val revision=versions.get(model.version)
        require(revision is Int && revision>0)
        return revision.takeIf { it>current }
    }

    fun verify(model:Model,key:ByteArray,signature:ByteArray,data:ByteArray):ShotAtlas {
        require(data.size in 128..ShotAtlas.MAX_BYTES && signature.size in 1..256)
        val verifier=Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
        verifier.update(domain)
        verifier.update(data)
        require(verifier.verify(signature))
        return ShotAtlas.read(data,model)
    }
}

/** All reads happen on demand, off the UI and camera threads. A broken,
 * missing or obsolete download may only remove suggestions. Never let a
 * cache failure disable the ordinary nominated solver. */
internal class AtlasStore(private val root:File,private val asset:(String,Int)->ByteArray) {
    constructor(context:Context):this(File(context.noBackupFilesDir,"wp-atlas"),{ name,limit->
        context.assets.open(name).use { it.limited(limit) }
    })
    private fun key()=asset("release-public-v3.der",1024)
    private fun packageFile(model:Model)=File(root,"signed-"+ShotAtlas.asset(model.version))
    // Bound the local observations across model versions. A change in
    // model/dynamics invalidates the whole local set on the next read.
    private val cache=File(root,"recent.bin")
    private val localLimit=AtlasLibrary.MAX_LOCAL*ShotAtlas.STRIDE+256

    private fun reference(model:Model):ShotAtlas? {
        val packed=runCatching {
            ShotAtlas.read(asset(ShotAtlas.asset(model.version),ShotAtlas.MAX_BYTES),model)
        }.getOrNull()
        val update=runCatching {
            val file=packageFile(model)
            if (!file.isFile || file.length() !in 1..AtlasRelease.MAX_PACKAGE.toLong()) return packed
            val input=DataInputStream(ByteArrayInputStream(file.inputStream().use { it.limited(AtlasRelease.MAX_PACKAGE) }))
            val signature=ByteArray(input.readInt().also { require(it in 1..256) })
            input.readFully(signature)
            AtlasRelease.verify(model,key(),signature,input.readBytes())
        }.getOrNull()
        return update?.takeIf { it.revision>(packed?.revision ?: 0) } ?: packed
    }

    fun open(model:Model):AtlasLibrary? {
        if (model.practice!=null || !PoolRelease.validVersion(model.version)) return null
        val local=runCatching {
            if (cache.isFile) ShotAtlas.read(cache.inputStream().use { it.limited(localLimit) },model)
                .takeIf { it.size<=AtlasLibrary.MAX_LOCAL } else null
        }.getOrNull()
        return AtlasLibrary(model,reference(model),local)
    }

    private fun replace(file:File,bytes:ByteArray) {
        check(root.isDirectory || root.mkdirs())
        val temp=File.createTempFile("atlas-",".tmp",root)
        try {
            temp.outputStream().use { it.write(bytes); it.fd.sync() }
            check(temp.renameTo(file))
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun saveRecent(library:AtlasLibrary,job:DirectShot) {
        library.remember(job)?.let { replace(cache,it) }
    }

    fun install(model:Model,expected:Int,signature:ByteArray,bytes:ByteArray) {
        require(model.practice==null && PoolRelease.validVersion(model.version))
        val next=AtlasRelease.verify(model,key(),signature,bytes)
        require(next.revision==expected && next.revision>(reference(model)?.revision ?: 0))
        val packed=ByteArrayOutputStream()
        DataOutputStream(packed).use {
            it.writeInt(signature.size)
            it.write(signature)
            it.write(bytes)
        }
        replace(packageFile(model),packed.toByteArray())
    }
}
