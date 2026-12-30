package com.wutflow.app

import android.content.Context
import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** Private diagnostic summary persists across app restarts. No screenshot,
 * automatic upload, model edits or Gallery entry. Export is user initiated. */
internal object LayoutAuditStore {
    private fun file(context:Context)=AtomicFile(File(context.filesDir,"wf-layout-audit.json"))
    fun save(context:Context,report:JSONObject){
        val out=file(context)
        val stream=out.startWrite()
        try {stream.write(report.toString(2).toByteArray(Charsets.UTF_8));out.finishWrite(stream)}
        catch(e:Exception){out.failWrite(stream);throw e}
    }
    fun read(context:Context):JSONObject?=runCatching{
        file(context).openRead().bufferedReader().use{JSONObject(it.readText())}
            .takeIf{it.optString("kind")=="wutflow-layout-audit" && it.optInt("schema")==1}
    }.getOrNull()
}
