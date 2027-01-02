package com.wutflow.app.pool

/** Centre-hit release prior for the recessed cloth, never a measurement.
 * The 25% anchor was fitted against the first straight leg of a recorded
 * real shot with the Thailand Cue; the end of that shot and a second
 * recording were not used to fit it. Outside 20..30% keep previous anchors.
 * Existing verified pull history takes precedence in PoolPreviewPhysics. */
internal object PoolReleaseCurve {
    private fun low(power:Double) = power*(2.70+.56*power)

    fun nominal(power:Double,dynamics:PoolDynamics=PoolDynamics.DEFAULT):Double {
        val soft25=dynamics[PoolParameter.RELEASE_25]
        val p30=dynamics[PoolParameter.RELEASE_30]
        val p50=dynamics[PoolParameter.RELEASE_50]
        val p75=dynamics[PoolParameter.RELEASE_75]
        val p100=dynamics[PoolParameter.RELEASE_100]
        require(power in .1..1.0)
        return when {
            power<=.20 -> low(power)
            power<=.25 -> low(power)+(soft25-low(.25))*((power-.20)/.05)
            power<=.30 -> soft25+(p30-soft25)*(power-.25)/.05
            power<=.50 -> p30+(p50-p30)*(power-.30)/.20
            power<=.75 -> p50+(p75-p50)*(power-.50)/.25
            else -> p75+(p100-p75)*(power-.75)/.25
        }
    }
}
