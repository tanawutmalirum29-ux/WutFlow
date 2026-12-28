package com.wutflow.app

import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal data class AppUpdate(val version:String,val code:Long) {
    val fileName get()="WutFlow-$version.apk"
}

/** Official APK releases only. Never install silently or replace the existing
 * signer: the Android installer independently enforces the upgrade signature. */
internal object AppUpdates {
    const val PACKAGE="com.wutflow.app"
    const val CERT="8e57162c57f7ddecf4eb39de0cae6b0fa21798958b6a4766507e146542f6d717"
    private const val ROOT="https://github.com/tanawutmalirum29-ux/WutFlow/releases"
    private const val MAX_APK=150L*1024*1024
    private val VERSION_PATTERN=Regex("(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})")
    private val HASH = Regex("[0-9a-f]{64}")
    private val RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    private val hosts=setOf("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com","github-releases.githubusercontent.com")
    internal fun allowed(url:URL)=url.protocol=="https" && url.host.lowercase() in hosts &&
        url.userInfo==null && (url.port==-1 || url.port==443)
    internal fun parse(json:String):AppUpdate {
        val v=JSONObject(json)
        require(v.keys().asSequence().toSet()==setOf("package","versionCode","versionName"))
        require(v.getString("package")==PACKAGE)
        val name=v.getString("versionName");val code=v.getLong("versionCode")
        val raw=v.get("versionCode");require(raw is Number && raw.toDouble()==code.toDouble())
        require(name.matches(VERSION_PATTERN) && code in 1..Int.MAX_VALUE.toLong())
        return AppUpdate(name,code)
    }
    internal fun newer(info:AppUpdate,currentCode:Long,currentVersion:String)=
        info.code>currentCode && VisionReleases.newer(info.version,currentVersion)
    internal fun checksum(text:String,info:AppUpdate):String {
        val matches=text.lineSequence().map{it.trim()}.filter{it.isNotEmpty()}.toList()
        require(matches.size==1)
        val line=Regex("([a-fA-F0-9]{64})\\s+\\*?([^\\s]+)").matchEntire(matches.single())
        require(line!=null && line.groupValues[2]==info.fileName)
        return line.groupValues[1].lowercase()
    }
    internal data class Transfer(val offset: Long, val total: Long)

    /** Append only a complete, contiguous suffix of the requested GitHub asset.
     * A proxy that ignores Range returns 200 and must replace, never append to, the part. */
    internal fun transfer(status: Int, start: Long, length: Long, range: String?): Transfer {
        require(start in 0 until MAX_APK && length in -1..MAX_APK)
        if (status == 200) return Transfer(0,length)
        require(status == 206 && start > 0)
        val fields = requireNotNull(RANGE.matchEntire(range.orEmpty())).groupValues
        val total = fields[3].toLong()
        require(total in (start + 1)..MAX_APK && fields[1].toLong() == start &&
            fields[2].toLong() == total - 1 && (length < 0 || length == total - start))
        return Transfer(start,total)
    }

    private fun <T> request(path:String,offset:Long=0,action:(InputStream,Transfer)->T):T {
        var url=URL(path)
        var start=offset
        repeat(6) {
            require(allowed(url))
            val c=url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects=false
            c.connectTimeout=15000;c.readTimeout=25000
            c.setRequestProperty("User-Agent","WutFlow/"+BuildConfig.VERSION_NAME)
            c.setRequestProperty("Accept-Encoding","identity")
            if (start > 0) c.setRequestProperty("Range","bytes=$start-")
            try {
                val status=c.responseCode
                if(status in listOf(301,302,303,307,308)) {
                    val location=requireNotNull(c.getHeaderField("Location"))
                    url=URL(url,location)
                } else {
                    if (status == 416 && start > 0) {
                        start = 0
                        url = URL(path)
                        return@repeat
                    }
                    if (status != 200 && status != 206) throw IOException("HTTP $status")
                    val plan = transfer(status,start,c.contentLengthLong,c.getHeaderField("Content-Range"))
                    return c.inputStream.use { action(it,plan) }
                }
            } finally { c.disconnect() }
        }
        error("Too many redirects")
    }
    fun latest():AppUpdate=request("$ROOT/latest/download/version.json"){s,_ -> parse(s.limited(4096).decodeToString())}
    fun releasePage(info: AppUpdate): Uri {
        require(info.version.matches(VERSION_PATTERN))
        return Uri.parse("$ROOT/tag/v" + info.version)
    }

    private fun directory(context: Context) = File(context.cacheDir,"apk-updates").canonicalFile

    internal fun verifiedFile(root: File, sha: String): File {
        require(sha.matches(HASH))
        val folder = File(root.canonicalFile,"verified")
        val file = File(folder,"$sha.apk")
        require(file.canonicalFile == file)
        return file
    }

    /** A cache directory may have different absolute and canonical paths on Android.
     * Keep one verified digest and compare names in the same directory during cleanup. */
    internal fun retainVerified(root: File, part: File, sha: String): File {
        val file = verifiedFile(root,sha)
        val folder = requireNotNull(file.parentFile)
        check(folder.isDirectory || folder.mkdirs())
        val size = part.length()
        check(size in 1..MAX_APK && part.renameTo(file))
        folder.listFiles().orEmpty().filter { it.name != file.name && it.extension == "apk" &&
            it.nameWithoutExtension.matches(HASH) }.forEach { it.delete() }
        check(file.isFile && file.length() == size)
        return file
    }

    private fun digest(file:File):String {
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf=ByteArray(65536)
            while(true){val n=input.read(buf);if(n<0)break;md.update(buf,0,n)}
        }
        return md.digest().joinToString(""){"%02x".format(it)}
    }
    @Suppress("DEPRECATION") private fun code(info:PackageInfo)=
        if(Build.VERSION.SDK_INT>=28)info.longVersionCode else info.versionCode.toLong()
    @Suppress("DEPRECATION") private fun certificates(info:PackageInfo):Set<String> {
        val sig=if(Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners else info.signatures
        return sig.orEmpty().map{it.toByteArray().sha256()}.toSet()
    }
    @Suppress("DEPRECATION") fun verifyArchive(context:Context,file:File,info:AppUpdate,expected:String) {
        if (!file.isFile) throw FileNotFoundException("Update file missing")
        require(context.packageName==PACKAGE && file.length() in 1..MAX_APK)
        require(newer(info,BuildConfig.VERSION_CODE.toLong(),BuildConfig.VERSION_NAME))
        if (digest(file) != expected) throw SecurityException("APK checksum mismatch")
        val flags=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pm=context.packageManager
        val apk=requireNotNull(pm.getPackageArchiveInfo(file.absolutePath,flags))
        require(apk.packageName==PACKAGE && code(apk)==info.code && apk.versionName==info.version)
        require(apk.applicationInfo?.flags?.and(ApplicationInfo.FLAG_DEBUGGABLE)==0)
        val installed = pm.getPackageInfo(PACKAGE,flags)
        require(code(apk) > code(installed))
        if (certificates(apk) != setOf(CERT) || certificates(installed) != setOf(CERT))
            throw SecurityException("APK signer mismatch")
    }
    data class Downloaded(val info:AppUpdate,val file:File,val sha:String)
    private fun preferences(context: Context) = context.getSharedPreferences("official-update",Context.MODE_PRIVATE)

    /** Recover after visiting Android's unknown-source settings or after process death.
     * Stored metadata identifies a candidate only. It never substitutes for verification. */
    @Synchronized fun staged(context: Context): Downloaded? {
        if (BuildConfig.DEBUG || context.packageName != PACKAGE) return null
        val prefs = preferences(context)
        val sha = prefs.getString("sha",null) ?: return null
        val info = AppUpdate(prefs.getString("version",null).orEmpty(),prefs.getLong("code",-1))
        val file = runCatching { verifiedFile(directory(context),sha) }.getOrNull()
        if (file != null && info.version.matches(VERSION_PATTERN) &&
            newer(info,BuildConfig.VERSION_CODE.toLong(),BuildConfig.VERSION_NAME) &&
            runCatching { verifyArchive(context,file,info,sha) }.isSuccess) {
            return Downloaded(info,file,sha)
        }
        file?.delete()
        prefs.edit().clear().apply()
        return null
    }

    internal fun copyTransfer(part: File, plan: Transfer, input: InputStream, progress: (Int?) -> Unit) {
        if (plan.offset > 0) check(part.isFile && part.length() == plan.offset)
        var total = plan.offset
        var previous = -2
        FileOutputStream(part,plan.offset > 0).use { out ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_APK && (plan.total < 0 || total <= plan.total))
                out.write(buffer,0,count)
                val pct = if (plan.total > 0) (total*100/plan.total).toInt() else -1
                if (pct != previous) {
                    previous = pct
                    progress(pct.takeIf { it >= 0 })
                }
            }
            out.fd.sync()
        }
        if (plan.total >= 0 && total != plan.total) throw IOException("Incomplete APK transfer")
    }

    @Synchronized fun download(context: Context, info: AppUpdate, progress: (Int?) -> Unit): Downloaded {
        check(!BuildConfig.DEBUG && context.packageName == PACKAGE) { "Official release only" }
        require(info.version.matches(VERSION_PATTERN) && newer(info,BuildConfig.VERSION_CODE.toLong(),BuildConfig.VERSION_NAME))
        staged(context)?.takeIf { it.info == info }?.let { return it }
        val url = "$ROOT/download/v" + info.version
        val sha = request("$url/SHA256SUMS-release.txt") { s,_ -> checksum(s.limited(4096).decodeToString(),info) }
        val root = directory(context)
        val staging = File(root,"pending")
        check(staging.isDirectory || staging.mkdirs())
        // The pending directory has no FileProvider mapping. Never share part files.
        val part = File(staging,"$sha.apk")
        require(part.canonicalFile == part)
        staging.listFiles().orEmpty().filter { it.name != part.name && it.extension == "apk" }.forEach { it.delete() }
        if (part.length() >= MAX_APK) check(part.delete())
        // A network error retains the part for the user's next attempt. A failed
        // checksum or package check discards it instead of retrying the same bytes.
        request("$url/" + info.fileName,part.length()) { input,plan ->
            copyTransfer(part,plan,input,progress)
        }
        try {
            verifyArchive(context,part,info,sha)
            val file = retainVerified(root,part,sha)
            check(preferences(context).edit().putString("sha",sha).putString("version",info.version)
                .putLong("code",info.code).commit())
            return Downloaded(info,file,sha)
        } finally {
            part.delete()
        }
    }

    @Synchronized fun installIntent(context: Context, download: Downloaded): Intent {
        check(!BuildConfig.DEBUG)
        val file = verifiedFile(directory(context),download.sha)
        require(file == download.file)
        verifyArchive(context,file,download.info,download.sha)
        return installerFor(context,file)
    }

    internal fun installerFor(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context,context.packageName+".apkupdate",file)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { clipData = ClipData.newRawUri(file.name,uri) }
    }
}
