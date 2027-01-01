package com.wutflow.app.block.control

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.wutflow.app.block.model.WbPlayExpectations
import java.lang.ref.WeakReference

/** Operator-selected data-only WB ZIP import. Non-exported activity; request
 * originates from a current in-app runtime and is single-use in RAM. Process
 * death/cancellation cannot leave any pending authority. A successful import
 * never starts input; fresh explicit Auto Start still required in game.
 */
class WbKnowledgeImportActivity:Activity() {
    private data class Request(val owner:WeakReference<WbRuntimeControl>,val scope:WbPlayExpectations?,val gate:Boolean)
    private var request:Request?=null
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        request=consume()
        if(request?.owner?.get()==null){finish();return}
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            addCategory(Intent.CATEGORY_OPENABLE);type="*/*"
        },REQUEST)
    }
    @Deprecated("Android document picker result")
    override fun onActivityResult(code:Int,result:Int,data:Intent?){
        super.onActivityResult(code,result,data)
        val r=request;request=null
        val owner=r?.owner?.get();val uri=data?.data
        if(code!=REQUEST || result!=RESULT_OK || r==null || owner==null || uri==null || uri.scheme!="content"){finish();return}
        Thread{
            val ok=if(r.gate)r.scope?.let{owner.importFieldGate(uri,it)}==true else owner.importCorpus(uri) || owner.importGameOverTemplate(uri)
            runOnUiThread{
                Toast.makeText(this,if(ok)"ตรวจและบันทึกไฟล์ที่ลงนามแล้ว • ยังไม่เริ่มเล่นอัตโนมัติ" else "ไฟล์ไม่ตรงกับลายเซ็นหรือกติกาที่ตรวจแล้ว",Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }
    companion object{
        private const val REQUEST=931
        @Volatile private var pending:Request?=null
        @Synchronized private fun consume()=pending.also{pending=null}
        /** Called only by optional details UI buttons, not from a URI intent.
         * Scope is captured while actual confirmed game is foreground. */
        @Synchronized internal fun open(context:Context,owner:WbRuntimeControl,gate:Boolean):Boolean{
            if(pending!=null)return false
            val scope=if(gate)owner.currentFieldScope()?:return false else null
            pending=Request(WeakReference(owner),scope,gate)
            return runCatching{
                context.startActivity(Intent(context,WbKnowledgeImportActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));true
            }.getOrElse{pending=null;false}
        }
    }
}
