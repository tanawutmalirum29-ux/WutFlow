package com.wutflow.app.pool

/** Centre-hit release prior for the recessed cloth, never a measurement.
 * The 25% anchor was fitted against the first straight leg of a recorded
 * real shot with the Thailand Cue; the end of that shot and a second
 * recording were not used to fit it. Outside 20..30% keep previous anchors.
 * Existing verified pull history takes precedence in PoolPreviewPhysics. */
internal object PoolReleaseCurve {
    private const val SOFT25 = .77
    private fun low(power:Double) = power*(2.70+.56*power)

    fun nominal(power:Double):Double {
        require(power in .1..1.0)
        return when {
            power<=.20 -> low(power)
            power<=.25 -> low(power)+(SOFT25-low(.25))*((power-.20)/.05)
            power<=.30 -> SOFT25+(.849-SOFT25)*(power-.25)/.05
            power<=.50 -> .849+(1.498-.849)*(power-.30)/.20
            power<=.75 -> 1.498+(2.70-1.498)*(power-.50)/.25
            else -> 2.70+(5.26-2.70)*(power-.75)/.25
        }
    }
}
