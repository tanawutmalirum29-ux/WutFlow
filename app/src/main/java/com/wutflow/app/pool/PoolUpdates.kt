package com.wutflow.app.pool

import android.content.Context
import com.wutflow.app.BuildConfig
import com.wutflow.app.VisionPacks
import com.wutflow.app.limited
import java.io.InputStream

/** Fetch from the official data-only WP release channel, without app login. */
internal class PoolUpdates(private val context:Context,
    private val fetch:(String,Int,(InputStream,Boolean)->Unit)->Unit=VisionPacks.Companion::fetch) {
    private val base="https://raw.githubusercontent.com/tanawutmalirum29-ux/WutFlow/main/pool-vision/"
    private fun remote(path:String,limit:Int):ByteArray {
        var bytes:ByteArray?=null
        fetch(base+path,0){stream,_->bytes=stream.limited(limit)}
        return requireNotNull(bytes)
    }
    fun available(store:PoolStore):String? {
        val latest=PoolRelease.discover(remote("latest-v1.json",1024),BuildConfig.VERSION_CODE)
        return latest.takeIf{PoolRelease.newer(it,store.officialVersion())}
    }

    data class Update(val version:String,val revision:Int?=null) {
        val label get()=if (revision==null) "WP $version" else "Shot Atlas r$revision • WP $version"
    }

    /** Reuse the explicit WP update check. Give a physics update priority
     * and look for a matching data revision only on the active model. */
    fun checkForUpdate(store:PoolStore):Update? {
        available(store)?.let { return Update(it) }
        val model=store.model()
        val revision=AtlasStore(context).open(model)?.revision ?: return null
        val next=AtlasRelease.discover(remote("atlas-v1.json",4096),model,revision) ?: return null
        return Update(model.version,next)
    }

    fun installUpdate(store:PoolStore,update:Update) {
        val next=update.revision
        if (next==null) {
            check(install(store,update.version))
            return
        }
        val model=store.model()
        require(model.version==update.version && PoolRelease.validVersion(model.version) && next>0)
        val prefix="atlas/v${ShotAtlas.SCHEMA}/${ShotAtlas.DYNAMICS}/${model.version}/$next/"
        val signature=remote(prefix+"atlas.sig",256)
        val data=remote(prefix+"atlas.bin",ShotAtlas.MAX_BYTES)
        AtlasStore(context).install(model,next,signature,data)
    }

    fun install(store:PoolStore,version:String):Boolean {
        require(PoolRelease.validVersion(version) && PoolRelease.newer(version,store.officialVersion()))
        val prefix="releases/$version/"
        val manifest=remote(prefix+"manifest.json",4096)
        val signature=remote(prefix+"manifest.sig",256)
        val key=context.assets.open("release-public-v3.der").use{it.readBytes()}
        val payload=remote(prefix+"model.json",4096)
        val verified=PoolRelease.verify(version,manifest,signature,key,payload,BuildConfig.VERSION_CODE)
        return store.installOfficial(verified)
    }
}
