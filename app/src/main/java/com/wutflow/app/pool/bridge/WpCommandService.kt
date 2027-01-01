package com.wutflow.app.pool.bridge

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import java.security.MessageDigest
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object WpCaller {
    const val PACKAGE="dev.wut.browser"
    // Official WutBrowser production certificate: docs/UPDATES.md at afcc8207.
    const val CERT="ed720ec7c91be313ee8ea4bc401e82aa1229abacd2353de7ebea0f49164aed71"
    fun allowed(packages:List<String>,signers:List<String>) =
        packages==listOf(PACKAGE)&&signers==listOf(CERT)
    @Suppress("DEPRECATION")
    fun verified(context:Context,uid:Int):Boolean = runCatching {
        val pm=context.packageManager
        val packages=pm.getPackagesForUid(uid)?.toList()?:emptyList()
        if(packages!=listOf(PACKAGE)||pm.getPackageUid(PACKAGE,0)!=uid)return false
        val flags=if(android.os.Build.VERSION.SDK_INT>=28)PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info=pm.getPackageInfo(PACKAGE,flags)
        val certs=if(android.os.Build.VERSION.SDK_INT>=28)info.signingInfo?.apkContentsSigners else info.signatures
        allowed(packages,certs?.map{sig->MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString(""){"%02x".format(it)}}?:emptyList())
    }.getOrDefault(false)
}

/** In-process owner/controller seam. Nothing persists a remote grant across
 * process death. Phase 02 registers its own controller, unregisters on close. */
internal object WpBridgeRuntime {
    @Volatile private var installed:WpLabController?=null
    @Volatile private var pairedClaim:Pair<String,String>?=null
    @Volatile private var labOpener:(()->Unit)?=null
    private val revokedInMemory=HashSet<String>()
    fun registerLabOpener(opener:()->Unit){labOpener=opener}
    fun unregisterLabOpener(opener:()->Unit){if(labOpener===opener)labOpener=null}
    private fun approvals(c:Context)=c.getSharedPreferences("wp_paired_owner",Context.MODE_PRIVATE)
    fun isPairedGrant(g:WpGrant)=pairedClaim?.first==g.session
    fun stopByOwner(c:Context)=synchronized(bridge){
        val id=pairedClaim?.second
        if(id!=null){
            revokedInMemory.add(id)
            val prefs=approvals(c)
            val revoked=prefs.getStringSet("revoked",emptySet()).orEmpty()+id
            // A local stop stays revoked even across process death.
            prefs.edit().putStringSet("revoked",revoked).commit()
        }
        pairedClaim=null
        bridge.revoke()
    }
    fun grantFromPaired(c:Context,session:String,device:String,approval:String):WpReply=synchronized(bridge){
        if(approval in revokedInMemory || approval in approvals(c).getStringSet("revoked",emptySet()).orEmpty())return@synchronized WpReply("NOT_AUTHORIZED")
        val current=bridge.current()
        val g=if(current!=null&&current.session==session&&current.device==device&&current.scope==WpScope.EXPERIMENT&&pairedClaim==(session to approval))current
            else bridge.grant(session,device,WpScope.EXPERIMENT)
        pairedClaim=session to approval
        // The already-approved paired host supplies the local stop/revoke path.
        // An extra notification is optional, not another consent gate.
        if(WpRemoteNotice.available(c))WpRemoteNotice.show(c,g)
        if(installed==null)labOpener?.invoke()
        WpReply(data=org.json.JSONObject().put("paired",true).put("ready",installed!=null))
    }
    private fun detachController(){
        val existing=bridge.current()
        if(existing!=null && isPairedGrant(existing)) runCatching{installed?.stopRemote(existing.session)}
        else bridge.revoke()
        installed=null
    }
    fun install(controller:WpLabController)=synchronized(bridge){
        if(installed!==controller){detachController();installed=controller}
    }
    fun uninstall(controller:WpLabController)=synchronized(bridge){
        if(installed===controller)detachController()
    }
    fun resumeLabIfNeeded(){if(installed==null)labOpener?.invoke()}
    val bridge=WpCommandBridge(System::currentTimeMillis,SystemClock::elapsedRealtime,
        {installed},{PoolLabCommandController.schema()}){ session->WpRemoteNotice.clear(session) }
}

/**
 * Explicit same-device Binder. The signed Host supplies a live pairing lease
 * Binder on each transaction. Its callback must check the existing PeerGrants
 * entry/consent, not trust an incoming network JSON assertion.
 * No network listener, accessibility gesture or shell bridge exists here.
 */
class WpCommandService:Service(){
    companion object {
        const val DESCRIPTOR="com.wutflow.app.WP_COMMAND_V1"
        const val LEASE_DESCRIPTOR="dev.wut.browser.WP_PAIRING_LEASE_V1"
        const val COMMAND=IBinder.FIRST_CALL_TRANSACTION
        const val DISCONNECT=IBinder.FIRST_CALL_TRANSACTION+1
        const val PAIRED_GRANT=IBinder.FIRST_CALL_TRANSACTION+2
    }
    private val leaseLock=Any()
    private val callbacks=ThreadPoolExecutor(0,2,30,TimeUnit.SECONDS,SynchronousQueue())
    private var leaseEpoch=0L
    private var activeLease:IBinder?=null
    private var activeGeneration=-1L
    private var recipient:IBinder.DeathRecipient?=null
    private fun detachLocked(){
        leaseEpoch++
        val old=activeLease; val death=recipient; val generation=activeGeneration
        if(old!=null&&death!=null)runCatching{old.unlinkToDeath(death,0)}
        activeLease=null;recipient=null;activeGeneration=-1
        if(generation>=0)WpBridgeRuntime.bridge.disconnected(generation)
    }
    private fun attach(lease:IBinder,generation:Long,expectedEpoch:Long):Boolean=synchronized(leaseLock){
        if(leaseEpoch!=expectedEpoch)return@synchronized false
        // This new lease has already passed the signed host live-grant check.
        // A re-bound host transport can replace its prior Binder without
        // revoking the current owner approval or clearing replay history.
        if(activeLease!=null&&(activeGeneration!=generation||activeLease?.isBinderAlive!=true||activeLease!=lease))detachLocked()
        if(activeLease!=null)return@synchronized activeLease==lease
        val death=IBinder.DeathRecipient { synchronized(leaseLock){if(activeLease==lease)detachLocked()} }
        try{lease.linkToDeath(death,0)}catch(_:Exception){return@synchronized false}
        activeLease=lease;recipient=death;activeGeneration=generation;true
    }
    private fun liveLease(lease:IBinder,command:WpCommand,scope:WpScope):Boolean=
        liveLeaseFor(lease,command.session,command.device,scope.name,command.expires)
    private fun liveLeaseFor(lease:IBinder,session:String,device:String,scope:String,expires:Long):Boolean {
        val task=try{callbacks.submit<Boolean>{checkLease(lease,session,device,scope,expires)}}catch(_:Exception){return false}
        return try{task.get(2,TimeUnit.SECONDS)}catch(_:Exception){task.cancel(true);false}
    }
    private fun checkLease(lease:IBinder,session:String,device:String,scope:String,expires:Long):Boolean {
        val data=Parcel.obtain();val reply=Parcel.obtain()
        return try{
            data.writeInterfaceToken(LEASE_DESCRIPTOR);data.writeString(session);data.writeString(device)
            data.writeString(scope);data.writeLong(expires)
            lease.transact(IBinder.FIRST_CALL_TRANSACTION,data,reply,0)&&
                run { reply.readException(); reply.readInt()==1 }
        }catch(_:Exception){false}finally{reply.recycle();data.recycle()}
    }
    private val endpoint=object:Binder(){
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
            if(code==INTERFACE_TRANSACTION){reply?.writeString(DESCRIPTOR);return true}
            if(code!=COMMAND&&code!=DISCONNECT&&code!=PAIRED_GRANT)return super.onTransact(code,data,reply,flags)
            if(reply==null)return false // never execute a oneway mutation
            var request:String?=null
            val result=try {
                if(!WpCaller.verified(this@WpCommandService,Binder.getCallingUid()))WpReply("NOT_AUTHORIZED")
                else {
                    data.enforceInterface(DESCRIPTOR)
                    if(code==DISCONNECT){
                        val lease=data.readStrongBinder();require(data.dataAvail()==0)
                        synchronized(leaseLock){
                            if(activeLease!=null&&activeLease!=lease)WpReply("NOT_AUTHORIZED")
                            else {detachLocked();WpReply(data=org.json.JSONObject().put("disconnected",true))}
                        }
                    }else if(code==PAIRED_GRANT){
                        val session=data.readString().orEmpty();val device=data.readString().orEmpty();val approval=data.readString().orEmpty()
                        val expires=data.readLong(); val lease=data.readStrongBinder()?:throw WpFailure("NOT_AUTHORIZED")
                        require(data.dataAvail()==0&&WpWire.id(session)&&WpWire.id(device)&&approval.matches(Regex("[0-9a-f]{64}")))
                        val remaining=expires-System.currentTimeMillis()
                        if(remaining !in 1..WpWire.MAX_TTL_MS)WpReply("EXPIRED")
                        else if(!lease.isBinderAlive||!liveLeaseFor(lease,session,device,"PAIRED_EXPERIMENT",expires))WpReply("NOT_AUTHORIZED")
                        else {
                            val identity=Binder.clearCallingIdentity()
                            try{WpBridgeRuntime.grantFromPaired(this@WpCommandService,session,device,approval)}
                            finally{Binder.restoreCallingIdentity(identity)}
                        }
                    }else{
                        val raw=data.readString()?:error("missing request")
                        val lease=data.readStrongBinder()?:throw WpFailure("NOT_AUTHORIZED")
                        require(data.dataAvail()==0)
                        val command=WpCommand.parse(raw);request=command.request
                        val grant=WpBridgeRuntime.bridge.current()
                        if(grant==null||grant.session!=command.session||grant.device!=command.device)WpReply("NOT_AUTHORIZED")
                        else if(command.expires<=System.currentTimeMillis()||command.expires-System.currentTimeMillis()>WpWire.MAX_TTL_MS)WpReply("EXPIRED")
                        else {
                            val scope=if(command.action in WpWire.edit)WpScope.EXPERIMENT else WpScope.READ
                            val epoch=synchronized(leaseLock){leaseEpoch}
                            if(scope==WpScope.EXPERIMENT&&grant.scope!=scope)WpReply("READ_ONLY")
                            else if(!liveLease(lease,command,scope))WpReply("NOT_AUTHORIZED")
                            else {
                                val identity=Binder.clearCallingIdentity()
                                try{
                                    // Recheck grant generation and expiry after the remote callback.
                                    synchronized(leaseLock){
                                        if(!attach(lease,grant.generation,epoch)||!lease.isBinderAlive)WpReply("NOT_AUTHORIZED")
                                        else if(!WpBridgeRuntime.isPairedGrant(grant)&&!WpRemoteNotice.available(this@WpCommandService)){WpBridgeRuntime.bridge.revoke();WpReply("NOT_AUTHORIZED")}
                                        else if(command.action=="stop"&&command.args.length()==0&&WpBridgeRuntime.isPairedGrant(grant)){WpBridgeRuntime.stopByOwner(this@WpCommandService);WpReply(data=org.json.JSONObject().put("remoteStopped",true))}
                                        else {
                                            if(command.action=="getStatus"&&WpBridgeRuntime.isPairedGrant(grant))WpBridgeRuntime.resumeLabIfNeeded()
                                            WpBridgeRuntime.bridge.execute(command,true,grant.generation)
                                        }
                                    }
                                }finally{Binder.restoreCallingIdentity(identity)}
                            }
                        }
                    }
                }
            }catch(e:WpFailure){WpReply(e.code)}
            catch(_:Exception){WpReply("MALFORMED_JSON")}
            reply.writeNoException();reply.writeString(result.json(request).toString());return true
        }
    }
    override fun onBind(intent:Intent?):IBinder=endpoint
    override fun onUnbind(intent:Intent?):Boolean { synchronized(leaseLock){detachLocked()};return false }
    override fun onDestroy(){synchronized(leaseLock){detachLocked()};callbacks.shutdownNow();super.onDestroy()}
}
