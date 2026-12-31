package com.wutflow.app.pool.research

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.view.WindowManager
import com.wutflow.app.BuildConfig
import com.wutflow.app.Game
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal object DeviceAudit {
    val target=Game.POOL.packageName
    fun root(context:Context)=File(context.filesDir,"wp-research").apply { mkdirs() }
    fun settings(context:Context)=context.getSharedPreferences("wp-research",Context.MODE_PRIVATE)
    private fun suHint()=listOf("/system/bin/su","/system/xbin/su","/sbin/su").any { File(it).canExecute() }
    fun rootStatus()=if (Process.myUid()==0) "UID_0" else if (suHint()) "SU_VISIBLE_NOT_REQUESTED" else "UNKNOWN"

    @Suppress("DEPRECATION")
    fun refreshRate(context:Context)=context.getSystemService(WindowManager::class.java)?.defaultDisplay?.refreshRate

    @Suppress("DEPRECATION")
    fun isCurrent(context:Context,scan:JSONObject):Boolean {
        val info=context.packageManager.getPackageInfo(target,0)
        return info.lastUpdateTime==scan.getLong("update_ms") && info.versionName==scan.getString("version")
    }

    @Suppress("DEPRECATION")
    fun inspect(context:Context,force:Boolean=false):JSONObject {
        val folder=root(context)
        val cache=File(folder,"scan.json")
        val previous=runCatching { JSONObject(cache.readText()) }.getOrNull()
        val flags=if (Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info=try { context.packageManager.getPackageInfo(target,flags) }
        catch (e:Exception) { return json("package" to target,"status" to "NOT_VISIBLE","reason" to e.javaClass.simpleName) }
        val app=requireNotNull(info.applicationInfo)
        val code=if (Build.VERSION.SDK_INT>=28) info.longVersionCode else info.versionCode.toLong()
        if (!force && previous!=null && previous.optLong("update_ms")==info.lastUpdateTime &&
            previous.optLong("code")==code && previous.optBoolean("complete")) return previous
        val signers=if (Build.VERSION.SDK_INT>=28) info.signingInfo?.apkContentsSigners else info.signatures
        val files=listOf(app.sourceDir)+app.splitSourceDirs.orEmpty()
        val apks=JSONArray(files.mapIndexed { i,path ->
            BinaryInspection.archive(File(path),if (i==0) "base.apk" else "split_${info.splitNames?.getOrNull(i-1) ?: i}.apk")
        })
        val complete=(0 until apks.length()).all { apks.getJSONObject(it).optString("integrity")=="SIZE_CRC_OK" }
        val arm64=(0 until apks.length()).any { index ->
            val libs=apks.getJSONObject(index).getJSONArray("libraries")
            (0 until libs.length()).any { libs.getJSONObject(it).getString("entry").startsWith("lib/arm64-v8a/") }
        }
        val scan=json("package" to target,"status" to "VISIBLE","version" to info.versionName,"code" to code,
            "arm64_v8a_entries_seen" to arm64,
            "version_match" to (info.versionName=="56.36.3" && code==4100L),
            "update_ms" to info.lastUpdateTime,"checked_ms" to System.currentTimeMillis(),
            "debuggable" to (app.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0),
            "installed_signer_sha256" to JSONArray(signers.orEmpty().map {
                MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex()
            }),"complete" to complete,"archives" to apks)
        val baseline=File(folder,"prior.json")
        if (previous!=null && previous.optBoolean("complete") && previous.optLong("code")!=code)
            folder.save("prior.json",previous.apply { remove("comparison") })
        if (baseline.exists() && complete) {
            val prior=folder.readJson("prior.json")
            scan.put("comparison",BinaryInspection.compare(prior.getJSONArray("archives"),apks)
                .put("previous_code",prior.getLong("code")))
        }
        if (complete || previous==null) folder.save("scan.json",scan)
        return scan
    }

    fun snapshot(context:Context,dir:File,scan:JSONObject,projection:Boolean) {
        val meta=JSONObject(scan.toString())
        val binary=json("archives" to meta.remove("archives"),"comparison" to meta.remove("comparison"),
            "limits" to "ZIP size/CRC and SHA-256 of accessible files. No publisher reference hash or signature verification. Non-ELF magic and entropy do not prove encryption. No loading, unpacking to disk or decryption.")
        dir.save("game_metadata.json",meta)
        dir.save("binary_inspection.json",binary)
        dir.save("device_info.json",json("sdk" to Build.VERSION.SDK_INT,"abis" to JSONArray(Build.SUPPORTED_ABIS.toList()),
            "refresh_hz" to refreshRate(context),"wp_version" to BuildConfig.VERSION_NAME,"wp_code" to BuildConfig.VERSION_CODE))
        dir.save("access_capabilities.json",json("source" to "DIRECT","package_status" to meta.optString("status"),
            "root" to rootStatus(),
            "projection_service" to (context.getSystemService(MediaProjectionManager::class.java)!=null),
            "projection_granted_for_run" to projection,"debuggable" to meta.opt("debuggable"),
            "foreground_check" to "Package only when WP access already enabled. Sampled once a second. Blank means unavailable.",
            "process" to "ActivityManager visible processes only. Not visible does not mean stopped.",
            "game_cpu" to "UNKNOWN","game_fps" to "UNKNOWN","display_latency" to "UNKNOWN",
            "physics_api" to "UNKNOWN","telemetry" to "No authorized game telemetry contract configured",
            "capture" to "Optical measurements only. No audio. Video masked outside detected table"))
    }
}

internal class RuntimeMetrics(context:Context) {
    private val manager=context.getSystemService(ActivityManager::class.java)
    private var cpu=Process.getElapsedCpuTime()
    private var time=SystemClock.elapsedRealtime()
    fun sample(log:ResearchLog,t:Long,fps:Double?,frameTime:Long?,foreground:Boolean?):String {
        val now=SystemClock.elapsedRealtime()
        val used=Process.getElapsedCpuTime()
        val percent=if (now>time) 100.0*(used-cpu)/(now-time) else null
        cpu=used
        time=now
        val mem=manager?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo) }
        val process=runCatching { manager?.runningAppProcesses?.firstOrNull { it.processName==DeviceAudit.target } }.getOrNull()
        val state=if (process==null) "UNKNOWN" else "VISIBLE_${process.importance}"
        val gamePss=process?.let { runCatching {
            manager?.getProcessMemoryInfo(intArrayOf(it.pid))?.firstOrNull()?.totalPss?.takeIf { size -> size>0 }
        }.getOrNull() }
        log.line(Stream.METRICS,listOf(t,fps,frameTime,percent,Debug.getPss(),mem?.availMem,mem?.totalMem,foreground,state,gamePss,
            null,log.dir.usableSpace).joinToString(",") { it?.toString().orEmpty() })
        return state
    }
}
