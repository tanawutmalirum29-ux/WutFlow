package com.wutflow.app

/** The offer is tied to this exact recording session, never the last gallery URI.
 * Stop and successful publication can arrive in either order. Consume once. */
internal class RecordingOfferGate<R:Any,C:Any> {
    private var active:R?=null
    private var ended=false
    private var clip:C?=null
    fun start(session:R?,record:Boolean) {
        active=session.takeIf { record }
        ended=false;clip=null
    }
    fun stopped(session:R):C? {
        if(active!==session)return null
        ended=true
        return take()
    }
    fun published(session:R,verified:C?):C? {
        if(active!==session)return null
        if(verified==null){active=null;clip=null;return null}
        clip=verified
        return take()
    }
    private fun take():C? {
        if(!ended)return null
        val result=clip ?: return null
        clip=null;active=null;return result
    }
}

/** Main-thread choice for a finished recording. Redrawing the panel or a
 * stale tap on a previous offer cannot grant permission for another clip. */
internal class RecordingChoice<C:Any> {
    var clip:C?=null
        private set
    private var sending=false
    fun offer(verified:C?) {
        if (!sending) clip=verified
    }
    fun choose(item:C,send:Boolean,submit:(C)->Unit) {
        if (item!==clip || sending) return
        if (!send) { clip=null;return }
        sending=true
        submit(item)
    }
    fun finished(retry:Boolean) {
        if (!retry) clip=null
        sending=false
    }
}
