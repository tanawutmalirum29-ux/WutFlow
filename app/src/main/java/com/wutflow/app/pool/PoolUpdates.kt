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
    /** The formula channel is independent of the legacy five-value AI
     * channel. Only signed data and known parameter IDs enter the solver. */
    fun syncFormula(store:PoolStore):Boolean {
        val version=PoolFormulaChannel.discover(remote("formulas/latest-v1.json",2048),BuildConfig.VERSION_CODE)
        if(!PoolRelease.newer(version,store.formulaVersion()))return false
        val prefix="formulas/releases/$version/"
        val key=context.assets.open("release-public-v3.der").use{it.readBytes()}
        val pack=PoolFormulaChannel.verify(version,remote(prefix+"manifest.json",2048),
            remote(prefix+"manifest.sig",256),key,remote(prefix+"formula.json",PoolFormulaChannel.MAX_BYTES),BuildConfig.VERSION_CODE)
        return store.installFormula(pack)
    }
    fun available(store:PoolStore):String? {
        val latest=PoolRelease.discover(remote("latest-v1.json",1024),BuildConfig.VERSION_CODE)
        return latest.takeIf{PoolRelease.newer(it,store.officialVersion())}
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
