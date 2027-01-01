package com.wutflow.app.pool.bridge

import android.os.Handler
import android.os.Looper
import com.wutflow.app.FloatingOverlayService
import com.wutflow.app.pool.PoolPhysicsSnapshot
import org.json.JSONObject

/** A recording is still owned by the existing local WP observer and offer.
 * This bridge only schedules explicit operations on the Android UI thread.
 * The response marks queued work, never an unverified encoder/upload result. */
internal class WpRecordingExtension(
    private val delegate: WpLabExtension,
    private val post: (Runnable)->Boolean = { Handler(Looper.getMainLooper()).post(it) },
    private val status: ()->JSONObject = { FloatingOverlayService.remoteWpRecordingStatus() },
    private val action: (String,String?)->JSONObject = { name,id -> FloatingOverlayService.remoteWpRecordingAction(name,id) },
    private val permitted: (WpCommand,()->Unit)->Boolean = { command, work ->
        // Same lock/order as the signed Binder admission. Revocation cannot
        // pass the check while a queued mutation is entering its commit point.
        synchronized(WpBridgeRuntime.bridge) {
            val grant=WpBridgeRuntime.bridge.current()
            if(grant==null||grant.session!=command.session||grant.device!=command.device||
                grant.scope!=WpScope.EXPERIMENT||command.expires<=System.currentTimeMillis()) false
            else { work(); true }
        }
    }
): WpLabExtension {
    companion object {
        val commands=setOf("getRecordingStatus","startPracticeRecording","stopPracticeRecording","sendPracticeRecording")
    }
    private data class Pending(val session:String,val request:String)
    private var pending:Pending?=null
    private var reading=false
    private var serial=0L
    private var snapshot=JSONObject().put("state","UNAVAILABLE")
    private fun state(queued:Boolean=false)=JSONObject(snapshot.toString()).apply {
        if(queued||pending!=null)put("pending",true)
    }

    override fun capabilities()=delegate.capabilities()+commands

    override fun execute(command:WpCommand,snapshot:PoolPhysicsSnapshot,revision:Long):WpReply {
        if(command.action !in commands)return delegate.execute(command,snapshot,revision)
        return synchronized(this) {
            val clipId=if(command.action=="sendPracticeRecording") {
                require(command.args.keys().asSequence().toSet()==setOf("clipId"))
                (command.args.get("clipId") as? String)?.also{require(WpWire.id(it))}
                    ?:throw IllegalArgumentException("clipId")
            } else { require(command.args.length()==0);null }

            if(command.action=="getRecordingStatus") {
                if(!reading && pending==null) {
                    reading=true
                    val marker=serial
                    if(!post(Runnable {
                        val result=runCatching{status()}.getOrElse{JSONObject().put("state","UNAVAILABLE")}
                        synchronized(this) {
                            if(marker==serial) {
                                // Keep a failed command's reason until a later edit.
                                val prior=this.snapshot
                                if(prior.has("reason") && !result.has("reason") &&
                                    prior.optString("state")==result.optString("state") &&
                                    prior.optString("clipId")==result.optString("clipId"))
                                    result.put("reason",prior.get("reason"))
                                this.snapshot=result
                                reading=false
                            }
                        }
                    }))reading=false
                }
                return@synchronized WpReply(revision=revision,data=state())
            }
            if(pending!=null)return@synchronized WpReply("BUSY",revision,state())
            val work=Pending(command.session,command.request)
            pending=work
            // Invalidate a read queued just before this action.
            ++serial;reading=false
            if(!post(Runnable {
                val ran=permitted(command) {
                    synchronized(this) {
                        if(pending==work) {
                            this.snapshot=runCatching{action(command.action,clipId)}.getOrElse{
                                JSONObject().put("state","FAILED").put("reason","CONTROLLER_ERROR")
                            }
                            pending=null
                        }
                    }
                }
                if(!ran)synchronized(this) {
                    if(pending==work){pending=null;this.snapshot=JSONObject().put("state","UNAVAILABLE").put("reason","NOT_AUTHORIZED")}
                }
            })) {
                pending=null
                return@synchronized WpReply("NOT_READY",revision,state())
            }
            WpReply(revision=revision,data=state(queued=true))
        }
    }

    override fun stopRemote(session:String) {
        synchronized(this){
            if(pending?.session==session)pending=null
            serial++;reading=false
            snapshot=JSONObject().put("state","UNAVAILABLE")
        }
        // Stop unsent requests, not the owner's locally controlled recording
        // or an already explicitly approved private transfer.
        delegate.stopRemote(session)
    }
}
