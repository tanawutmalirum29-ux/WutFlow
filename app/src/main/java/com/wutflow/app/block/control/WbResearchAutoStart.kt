package com.wutflow.app.block.control

import com.wutflow.app.block.WbGeometry
import com.wutflow.app.block.model.WbModelFormat

/**
 * Volatile, one-use request created only by the user's local Start Auto tap.
 * The Android projection consent changes the strict foreground generation.
 * Do not bind a gesture permit before returning from that consent. Instead
 * keep only the requested game geometry, then grant the existing research
 * permit once a freshly captured strict-target frame has a playable board.
 * This request itself cannot authorize any input.
 */
internal class WbResearchAutoStart private constructor(
    val geometry:WbGeometry,val liftY:Double,private val requestedAt:Long
){
    enum class Result { WAIT,READY,REJECT }
    fun expired(now:Long)=now<requestedAt||now-requestedAt>120_000L
    fun review(frame:WbLiveFrame,current:WbLiveTarget?,now:Long):Result {
        if(expired(now)||current==null||current.geometry!=geometry||
            frame.target!=current||frame.profileId!=geometry.packageId||
            frame.origin!=WbFrameOrigin.REAL_SCREEN||frame.capturedAtMs<requestedAt)return Result.REJECT
        if(!frame.usable(now)||frame.masks()==null||frame.masks()!!.none{it!=null}||
            WbControlRule.alreadyFullLine(requireNotNull(frame.board))||
            !frame.scoreContext||!WbModelFormat.hashPattern.matches(frame.scoreHash.orEmpty())||
            !WbModelFormat.hashPattern.matches(frame.researchSceneSha256.orEmpty()))return Result.WAIT
        return Result.READY
    }
    companion object {
        fun fromExplicitTap(geometry:WbGeometry,liftY:Double,now:Long):WbResearchAutoStart?=
            if(geometry.valid&&now>0&&liftY.isFinite()&&liftY in -2.0..2.0)WbResearchAutoStart(geometry,liftY,now)else null
    }
}
