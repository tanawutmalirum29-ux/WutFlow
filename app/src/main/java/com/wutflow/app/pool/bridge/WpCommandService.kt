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
    fun install(controller:WpLabController)=synchronized(bridge){ bridge.revoke(); installed=controller }
    fun uninstall(controller:WpLabController)=synchronized(bridge){ if(installed===controller){bridge.revoke();installed=null} }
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
        if(activeLease!=null&&(activeGeneration!=generation||activeLease?.isBinderAlive!=true))detachLocked()
        if(activeLease!=null)return@synchronized activeLease==lease
        val death=IBinder.DeathRecipient { synchronized(leaseLock){if(activeLease==lease)detachLocked()} }
        try{lease.linkToDeath(death,0)}catch(_:Exception){return@synchronized false}
        activeLease=lease;recipient=death;activeGeneration=generation;true
    }
    private fun liveLease(lease:IBinder,command:WpCommand,scope:WpScope):Boolean {
        val task=try{callbacks.submit<Boolean>{checkLease(lease,command,scope)}}catch(_:Exception){return false}
        return try{task.get(2,TimeUnit.SECONDS)}catch(_:Exception){task.cancel(true);false}
    }
    private fun checkLease(lease:IBinder,command:WpCommand,scope:WpScope):Boolean {
        val data=Parcel.obtain();val reply=Parcel.obtain()
        return try{
            data.writeInterfaceToken(LEASE_DESCRIPTOR);data.writeString(command.session);data.writeString(command.device)
            data.writeString(scope.name);data.writeLong(command.expires)
            lease.transact(IBinder.FIRST_CALL_TRANSACTION,data,reply,0)&&
                run { reply.readException(); reply.readInt()==1 }
        }catch(_:Exception){false}finally{reply.recycle();data.recycle()}
    }
    private val endpoint=object:Binder(){
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
            if(code==INTERFACE_TRANSACTION){reply?.writeString(DESCRIPTOR);return true}
            if(code!=COMMAND&&code!=DISCONNECT)return super.onTransact(code,data,reply,flags)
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
                                        else if(!WpRemoteNotice.available(this@WpCommandService)){WpBridgeRuntime.bridge.revoke();WpReply("NOT_AUTHORIZED")}
                                        else WpBridgeRuntime.bridge.execute(command,true,grant.generation)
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
