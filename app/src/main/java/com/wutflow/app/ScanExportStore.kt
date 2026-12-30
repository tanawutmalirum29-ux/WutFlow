package com.wutflow.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

internal data class SavedScanExport(val uri:Uri,val name:String,val inDownloads:Boolean,val bytes:Int)

/** Explicitly requested export. Prefer Android Downloads, no document-picker
 * dependency. A read-only grantable app URI is the fallback on older/limited
 * devices. Nothing is sent until the user chooses a share destination. */
internal object ScanExportStore {
    @Volatile var lastSaved:SavedScanExport?=null
        private set
    fun clearLastSaved(){lastSaved=null}
    private const val MAX=5*1024*1024
    internal fun directory(context:Context)=File(context.cacheDir,"scan-exports").apply{mkdirs()}
    fun save(context:Context,payload:String,session:Int=ScanLayoutJournal.sessionId(),audit:Boolean=false):SavedScanExport {
        val data=payload.toByteArray(Charsets.UTF_8)
        require(data.size in 1..MAX)
        val name=(if(audit)"WutFlow-audit-" else "WutFlow-layout-")+System.currentTimeMillis()+".json"
        val result=if(Build.VERSION.SDK_INT>=29) runCatching {
            val resolver=context.contentResolver
            val values=ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME,name)
                put(MediaStore.MediaColumns.MIME_TYPE,"application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS+"/WutFlow")
                put(MediaStore.MediaColumns.IS_PENDING,1)
            }
            val uri=requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values))
            try {
                requireNotNull(resolver.openOutputStream(uri,"w")).use{it.write(data)}
                check(resolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null)==1)
                val actual=requireNotNull(resolver.openInputStream(uri)).use{it.limited(MAX)}
                check(actual.contentEquals(data))
                SavedScanExport(uri,name,true,data.size)
            } catch(e:Exception) {runCatching{resolver.delete(uri,null,null)};throw e}
        }.getOrNull() else null
        val saved=result?:run {
            val dir=directory(context);val file=File(dir,name);val tmp=File(dir,"$name.part")
            try {
                tmp.writeBytes(data);check(tmp.renameTo(file));check(file.readBytes().contentEquals(data))
                // Keep a bounded local fallback cache without touching Downloads.
                dir.listFiles().orEmpty().filter{it.name.endsWith(".json")}.sortedByDescending{it.lastModified()}
                    .drop(8).forEach{it.delete()}
                SavedScanExport(Uri.Builder().scheme("content").authority(context.packageName+".scanexport").appendPath(name).build(),name,false,data.size)
            } finally {tmp.delete()}
        }
        if(!audit)ScanLayoutJournal.publishIfCurrent(session){lastSaved=saved}
        return saved
    }
    fun share(saved:SavedScanExport):Intent=Intent(Intent.ACTION_SEND).setType("application/json")
        .putExtra(Intent.EXTRA_STREAM,saved.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData=android.content.ClipData.newRawUri(saved.name,saved.uri) }
}

/** Read-only provider for files made by the explicit export action. No arbitrary
 * paths, write operations, or filesystem access outside the private cache. */
class ScanExportProvider:ContentProvider() {
    override fun onCreate()=true
    private fun resolve(uri:Uri):File {
        val ctx=requireNotNull(context)
        require(uri.authority==ctx.packageName+".scanexport" && uri.pathSegments.size==1)
        val name=uri.pathSegments.single()
        require(name.matches(Regex("WutFlow-(?:layout|audit)-[0-9]{1,20}\\.json")))
        val root=ScanExportStore.directory(ctx).canonicalFile
        val f=File(root,name).canonicalFile
        require(f.parentFile==root && f.isFile)
        return f
    }
    override fun getType(uri:Uri):String="application/json"
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor {
        val file=resolve(uri)
        val columns=projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns.toTypedArray()).apply {
            addRow(columns.map { when(it){OpenableColumns.DISPLAY_NAME->file.name;OpenableColumns.SIZE->file.length();else->null} })
        }
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor {
        require(mode=="r")
        return ParcelFileDescriptor.open(resolve(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
