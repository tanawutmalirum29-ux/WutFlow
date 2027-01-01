package com.wutflow.app.block.control

import com.wutflow.app.block.simulator.SearchPlan
import com.wutflow.app.block.simulator.SearchTermination
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Local advisory-only memo of exhausted searches. No image, device ID, score,
 * wall-clock play history, or input permission is stored. Different sessions
 * may reuse an exact logical state, but the live controller must still verify
 * two fresh frames, current foreground target and every remaining placement.
 *
 * Use the planner's background worker. Version the key when solver, feature
 * evaluation or line-clear semantics change (including learned predictors).
 */
internal class WbExactPlanCache(private val directory:File,private val maxEntries:Int=512) {
    init { require(maxEntries in 1..512) }

    companion object {
        const val ALGORITHM_REVISION="wb-exact-plan-v1:simultaneous-8x8:solver-eval-combo-v1"
        private const val FORMAT=1
        private const val MAX_BYTES=128
        private val namePattern=Regex("[0-9a-f]{64}\\.plan")
        private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        private fun hex(bytes:ByteArray)=bytes.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}

        /** Canonical binary encoding avoids ambiguous delimiters. The corpus
         * is hashed by actual mask contents, not trusted revision alone. */
        fun key(input:WbPlanInput,context:WbSearchContext):String?=runCatching {
            require(context.allowPlanMemory && input.profileId==context.profileId)
            require(input.pieces.size in 1..3 && input.pieces.keys.all{it in 0..2})
            require(input.pieces.values.all{WbControlShape.parse(it)!=null})
            require(!WbControlRule.alreadyFullLine(input.board))
            val bytes=ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeUTF(ALGORITHM_REVISION)
                out.writeUTF(context.profileId)
                out.writeUTF(context.revision)
                out.writeUTF(context.assistPace?.name.orEmpty())
                out.writeInt(context.comboPolicy?.strength?:-1)
                out.writeInt(context.weights.values.size)
                context.weights.values.forEach(out::writeInt)
                val masks=context.shapes.map{it.mask}.sorted()
                require(masks.size in 1..4096 && input.pieces.values.all{it in masks})
                out.writeInt(masks.size);masks.forEach(out::writeUTF)
                out.writeLong(input.board)
                out.writeInt(input.pieces.size)
                input.pieces.toSortedMap().forEach{(slot,mask)->out.writeInt(slot);out.writeUTF(mask)}
            }
            hex(sha(bytes.toByteArray()))
        }.getOrNull()

        private fun checked(input:WbPlanInput,actions:List<WbControlAction>):Boolean {
            if(actions.isEmpty()||actions.size!=input.pieces.size||actions.map{it.slot}.toSet()!=input.pieces.keys)return false
            if(WbControlRule.alreadyFullLine(input.board))return false
            var board=input.board
            for(action in actions){
                val shape=input.pieces[action.slot]?.let(WbControlShape::parse)?:return false
                val result=WbControlRule.apply(board,shape,action.x,action.y)?:return false
                if(result.board!=action.expectedBoard)return false
                board=result.board
            }
            return true
        }
    }

    fun lookup(input:WbPlanInput,context:WbSearchContext):WbPlanDecision.Ready? {
        val key=key(input,context)?:return null
        val file=File(directory,"$key.plan")
        return runCatching{
            if(!file.isFile||file.length() !in 1L..MAX_BYTES.toLong())return null
            val bytes=file.readBytes()
            if(bytes.size<32||bytes.size>MAX_BYTES)return null
            val payload=bytes.copyOfRange(0,bytes.size-32)
            if(!MessageDigest.isEqual(sha(payload),bytes.copyOfRange(payload.size,bytes.size)))return null
            val actions=DataInputStream(ByteArrayInputStream(payload)).use { data ->
                if(data.readUnsignedByte()!=FORMAT)return null
                val storedKey=ByteArray(32);data.readFully(storedKey)
                if(hex(storedKey)!=key)return null
                val count=data.readUnsignedByte()
                if(count!=input.pieces.size||count !in 1..3)return null
                List(count){WbControlAction(data.readUnsignedByte(),data.readUnsignedByte(),data.readUnsignedByte(),data.readLong())}
                    .also{if(data.read()!=-1)return null}
            }
            if(!checked(input,actions))return null
            file.setLastModified(System.currentTimeMillis())
            WbPlanDecision.Ready(actions,emptySearchExhausted=true,comboPlanned=context.comboPolicy!=null,reusedMemory=true)
        }.getOrNull()
    }

    /** Do not persist a cutoff, even if it found a legal complete sequence:
     * later sessions must remain free to find a better plan. EMPTY_GOAL is
     * also deliberately not stored: only exhaustive searches qualify. */
    fun remember(input:WbPlanInput,context:WbSearchContext,plan:SearchPlan) {
        if(plan.termination!=SearchTermination.EXHAUSTED||!plan.completeBatch)return
        val key=key(input,context)?:return
        val actions=plan.steps.map{WbControlAction(it.action.slot,it.action.x,it.action.y,it.result.board.bits)}
        if(!checked(input,actions))return
        runCatching{
            if(!directory.isDirectory&&!directory.mkdirs())return
            val payload=ByteArrayOutputStream()
            DataOutputStream(payload).use { data ->
                data.writeByte(FORMAT)
                data.write(key.chunked(2).map{it.toInt(16).toByte()}.toByteArray())
                data.writeByte(actions.size)
                actions.forEach{data.writeByte(it.slot);data.writeByte(it.x);data.writeByte(it.y);data.writeLong(it.expectedBoard)}
            }
            val body=payload.toByteArray()
            val bytes=body+sha(body)
            require(bytes.size<=MAX_BYTES)
            val file=File(directory,"$key.plan")
            val tmp=File.createTempFile("wb-cache-",".tmp",directory)
            try{
                FileOutputStream(tmp).use{it.write(bytes);it.fd.sync()}
                // On failure, keep old entry and simply recompute next time.
                Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            }finally{tmp.delete()}
            trim()
        }
    }

    private fun trim(){
        val now=System.currentTimeMillis()
        val files=directory.listFiles()?:return
        // Remove abandoned transaction scratch, but not another still-active
        // writer's temporary file. Directory belongs exclusively to this memo.
        files.filter{it.name.startsWith("wb-cache-")&&it.name.endsWith(".tmp")&&now-it.lastModified()>86_400_000L}
            .forEach{it.delete()}
        val entries=files.filter{it.isFile&&namePattern.matches(it.name)}
            .sortedWith(compareBy<File>{it.lastModified()}.thenBy{it.name})
        entries.take((entries.size-maxEntries).coerceAtLeast(0)).forEach{it.delete()}
    }
}
