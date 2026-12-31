package com.wutflow.app.block.model

import java.security.PublicKey
import java.security.Signature

/**
 * Model authenticity never authorizes input. Runtime may enable auto only
 * with a separately reviewed device-specific field certificate and a fresh
 * local user start for that exact session. No setter from sync data, remote
 * feature flag or model manifest can flip this gate.
 */
internal data class WbPlayExpectations(
    val modelCompatibility:WbModelCompatibility,
    val installationId:String,
    val gamePackage:String,
    val geometrySha256:String
)
internal class WbPlayGate private constructor(
    val scope:WbPlayExpectations,val approvalId:String,val expiresEpochMs:Long,
    val dragDurationMs:Long,val liftXCells:Double,val liftYCells:Double,val sceneGuardSha256:String
){
    fun valid(expected:WbPlayExpectations,wallMs:Long)=scope==expected && wallMs in 1 until expiresEpochMs
    companion object {
        fun verify(manifest:ByteArray,signature:ByteArray,key:PublicKey?,scope:WbPlayExpectations,nowEpochMs:Long):WbPlayGate?=runCatching{
            require(key!=null && manifest.size in 1..WbModelFormat.MAX_MANIFEST && signature.size in 1..WbModelFormat.MAX_SIGNATURE)
            val check=Signature.getInstance(WbModelFormat.signAlgorithm(key))
            check.initVerify(key);check.update(manifest);require(check.verify(signature))
            with(WbModelFormat){
                val o=objectOf(manifest)
                require(fields(o)==setOf("schema","kind","status","approval_id","profile_id","runtime","rule_sha256",
                    "registry_sha256","installation_id","game_package","geometry_sha256","vision_report_sha256",
                    "rules_report_sha256","simulator_report_sha256","live_drag_report_sha256","scene_guard_sha256","expires_epoch_ms",
                    "drag_duration_ms","lift_x_millicells","lift_y_millicells"))
                require(integer(o,"schema")==1 && string(o,"kind")=="wb_live_play_gate" && string(o,"status")=="approved_field_test")
                require(id(o,"profile_id")==scope.modelCompatibility.profileId && integer(o,"runtime")==scope.modelCompatibility.runtime)
                require(digest(o,"rule_sha256")==scope.modelCompatibility.ruleSha256 && digest(o,"registry_sha256")==scope.modelCompatibility.registrySha256)
                require(id(o,"installation_id")==scope.installationId && id(o,"game_package")==scope.gamePackage &&
                    digest(o,"geometry_sha256")==scope.geometrySha256)
                // The signing authority must independently review each report
                // before issuing this certificate; hashes bind exact reports.
                listOf("vision_report_sha256","rules_report_sha256","simulator_report_sha256","live_drag_report_sha256").forEach{digest(o,it)}
                val expiry=o.get("expires_epoch_ms")
                require(expiry is Long || expiry is Int)
                val expires=(expiry as Number).toLong()
                require(nowEpochMs>0 && expires>nowEpochMs && expires-nowEpochMs<=90L*24*60*60*1000)
                val drag=integer(o,"drag_duration_ms")
                val x=integer(o,"lift_x_millicells");val y=integer(o,"lift_y_millicells")
                require(drag in 200..1200 && x in -2000..2000 && y in -2000..2000)
                WbPlayGate(scope,id(o,"approval_id"),expires,drag.toLong(),x/1000.0,y/1000.0,digest(o,"scene_guard_sha256"))
            }
        }.getOrNull()
    }
}
