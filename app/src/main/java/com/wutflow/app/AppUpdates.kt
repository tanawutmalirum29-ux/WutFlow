package com.wutflow.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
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
    private val FILE_PATTERN=Regex("WutFlow-[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}\\.apk")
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
    private fun <T> request(path:String,action:(InputStream,Long)->T):T {
        var url=URL(path)
        repeat(6) {
            require(allowed(url))
            val c=url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects=false
            c.connectTimeout=15000;c.readTimeout=25000
            c.setRequestProperty("User-Agent","WutFlow/"+BuildConfig.VERSION_NAME)
            try {
                val status=c.responseCode
                if(status in listOf(301,302,303,307,308)) {
                    val location=requireNotNull(c.getHeaderField("Location"))
                    url=URL(url,location)
                } else {
                    check(status==200) {"HTTP $status"}
                    return c.inputStream.use { action(it,c.contentLengthLong) }
                }
            } finally { c.disconnect() }
        }
        error("Too many redirects")
    }
    fun latest():AppUpdate=request("$ROOT/latest/download/version.json"){s,_ -> parse(s.limited(4096).decodeToString())}
    internal fun directory(context:Context)=File(context.cacheDir,"apk-updates").apply{mkdirs()}
    internal fun resolve(context:Context,name:String):File {
        require(name.matches(FILE_PATTERN))
        val root=directory(context).canonicalFile
        return File(root,name).canonicalFile.also{require(it.parentFile==root)}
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
        require(context.packageName==PACKAGE && file.isFile && file.length() in 1..MAX_APK)
        require(newer(info,BuildConfig.VERSION_CODE.toLong(),BuildConfig.VERSION_NAME))
        check(digest(file)==expected) {"APK checksum mismatch"}
        val flags=if(Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pm=context.packageManager
        val apk=requireNotNull(pm.getPackageArchiveInfo(file.absolutePath,flags))
        require(apk.packageName==PACKAGE && code(apk)==info.code && apk.versionName==info.version)
        require(apk.applicationInfo?.flags?.and(ApplicationInfo.FLAG_DEBUGGABLE)==0)
        require(certificates(apk)==setOf(CERT) && certificates(pm.getPackageInfo(PACKAGE,flags))==setOf(CERT)) {"APK signer mismatch"}
    }
    data class Downloaded(val info:AppUpdate,val file:File,val sha:String)
    fun download(context:Context,info:AppUpdate,progress:(Int?)->Unit):Downloaded {
        check(!BuildConfig.DEBUG && context.packageName==PACKAGE) {"Official release only"}
        require(newer(info,BuildConfig.VERSION_CODE.toLong(),BuildConfig.VERSION_NAME))
        val root="$ROOT/download/v"+info.version
        val sha=request("$root/SHA256SUMS-release.txt"){s,_ -> checksum(s.limited(4096).decodeToString(),info)}
        val file=resolve(context,info.fileName)
        if(file.exists() && runCatching{verifyArchive(context,file,info,sha)}.isSuccess)return Downloaded(info,file,sha)
        file.delete()
        val staging=File(directory(context),"pending").apply{mkdirs()}
        val part=File(staging,info.fileName)
        try {
            request("$root/"+info.fileName) { input,length ->
                require(length<=MAX_APK)
                var total=0L;var previous=-2
                part.outputStream().use{out->
                    val buffer=ByteArray(65536)
                    while(true) {
                        val n=input.read(buffer);if(n<0)break
                        total+=n;require(total<=MAX_APK)
                        out.write(buffer,0,n)
                        val pct=if(length>0)(total*100/length).toInt().coerceIn(0,100) else -1
                        if(pct!=previous){previous=pct;progress(pct.takeIf{it>=0})}
                    }
                }
                require(length<=0 || total==length)
            }
            verifyArchive(context,part,info,sha)
            check(part.renameTo(file))
            directory(context).listFiles().orEmpty().filter{it!=file && it.name.endsWith(".apk")}.forEach{it.delete()}
            return Downloaded(info,file,sha)
        }finally{part.delete();staging.delete()}
    }
    fun installIntent(context:Context,download:Downloaded):Intent {
        val uri=Uri.Builder().scheme("content").authority(context.packageName+".apkupdate").appendPath(download.file.name).build()
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {clipData=ClipData.newRawUri(download.file.name,uri)}
    }
}

/** Only explicit installation grants can read one private verified APK path. */
class ApkUpdateProvider:ContentProvider() {
    override fun onCreate()=true
    private fun resolve(uri:Uri):File {
        val ctx=requireNotNull(context)
        require(uri.authority==ctx.packageName+".apkupdate" && uri.pathSegments.size==1)
        return AppUpdates.resolve(ctx,uri.pathSegments.single()).also{require(it.isFile)}
    }
    override fun getType(uri:Uri)="application/vnd.android.package-archive"
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor {
        val f=resolve(uri);val cols=projection?.toList()?:listOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols.toTypedArray()).apply {addRow(cols.map{when(it){OpenableColumns.DISPLAY_NAME->f.name;OpenableColumns.SIZE->f.length();else->null}})}
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        require(mode=="r")
        return ParcelFileDescriptor.open(resolve(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
