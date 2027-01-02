package com.wutflow.app.pool

internal enum class PoolGroup { LAUNCH, FLAT, RAIL, COLLISION, SPIN, SLIDE, ROLL, OBJECT, CUE, TRACKING, POCKET }
internal enum class PoolNumber { DOUBLE, INT }

/** All solvers accept either a legacy five-coefficient input or the full
 * model. A lab override is never part of the signed coefficient array. */
internal sealed interface PhysicsInput {
    val k:Coefficients
    val dynamics:PoolDynamics get()=PoolDynamics.DEFAULT
}

/** Sparse immutable overrides for all non-channel groups. The only writer
 * goes through the same registry validation as profile restore. */
@ConsistentCopyVisibility
internal data class PoolDynamics private constructor(private val overrides:Map<PoolParameter,Double>) {
    operator fun get(p:PoolParameter)=overrides[p] ?: p.baseline
    fun with(p:PoolParameter,value:Double):PoolDynamics {
        require(!p.coefficient)
        val normalized=p.normalize(value)
        return PoolDynamics(if (normalized==p.baseline) overrides-p else overrides+(p to normalized))
    }
    companion object { val DEFAULT=PoolDynamics(emptyMap()) }
}

/** Stable IDs and units for the WP lab. H = one table height. Fixed entries
 * report the actual solver value; a missing range means read-only, not unbounded.
 * See docs/WP_PHYSICS_PARAMETERS_TH.md for formulas and evidence. */
internal enum class PoolParameter(
    val id:String, val group:PoolGroup, val unit:String, val baseline:Double,
    val range:ClosedFloatingPointRange<Double>?=null,
    val coefficient:Boolean=false, val type:PoolNumber=PoolNumber.DOUBLE
) {
    SPEED("speed",PoolGroup.LAUNCH,"H/s",2.10,1.0..3.0,coefficient=true),
    DRAG("drag",PoolGroup.FLAT,"H/s²",.59,.25..1.2,coefficient=true),
    CUSHION("cushion",PoolGroup.RAIL,"ratio",.78,.5..1.0,coefficient=true),
    RESTITUTION("restitution",PoolGroup.COLLISION,"ratio",.91,.65..1.0,coefficient=true),
    SPIN("spin",PoolGroup.SPIN,"gain",.095,.0.. .25,coefficient=true),

    RELEASE_OFFSET("release_offset",PoolGroup.LAUNCH,"H/s",PoolPhysics.RELEASE_OFFSET,0.0.. .1485),
    FULL_RELEASE("full_release",PoolGroup.LAUNCH,"H/s",PoolPhysics.FULL_RELEASE),
    FULL_CORRECTION("full_correction",PoolGroup.LAUNCH,"H/s",PoolPhysics.FULL_CORRECTION),
    SLIDE_DRAG("slide_drag",PoolGroup.SLIDE,"H/s²",PoolPhysics.SLIDE_DRAG),
    CENTRE_SLIDE_DRAG("centre_slide_drag",PoolGroup.SLIDE,"H/s²",PoolPhysics.CENTRE_SLIDE_DRAG,PoolPhysics.CONTACT_SLIDE_DRAG..PoolPhysics.SLIDE_DRAG),
    FULL_SLIDE_DRAG("full_slide_drag",PoolGroup.SLIDE,"H/s²",PoolPhysics.FULL_SLIDE_DRAG),
    CONTACT_SLIDE_DRAG("contact_slide_drag",PoolGroup.SLIDE,"H/s²",PoolPhysics.CONTACT_SLIDE_DRAG),
    ROLL_DRAG("roll_drag",PoolGroup.ROLL,"H/s²",PoolPhysics.ROLL_DRAG,ExpertKind.DRAG.low..ExpertKind.DRAG.high),
    RAIL_NORMAL("rail_normal",PoolGroup.OBJECT,"ratio",PoolPhysics.RAIL_NORMAL),
    RAIL_TANGENT("rail_tangent",PoolGroup.OBJECT,"ratio",PoolPhysics.RAIL_TANGENT),
    CUE_ROLL_RAIL_NORMAL("cue_roll_rail_normal",PoolGroup.CUE,"ratio",PoolPhysics.CUE_ROLL_RAIL_NORMAL),
    CUE_ROLL_RAIL_TANGENT("cue_roll_rail_tangent",PoolGroup.CUE,"ratio",PoolPhysics.CUE_ROLL_RAIL_TANGENT),
    FULL_RAIL_NORMAL("full_rail_normal",PoolGroup.RAIL,"ratio",PoolPhysics.FULL_RAIL_NORMAL),
    FULL_RAIL_TANGENT("full_rail_tangent",PoolGroup.RAIL,"ratio",PoolPhysics.FULL_RAIL_TANGENT),
    DIAGONAL_TANGENT("diagonal_tangent",PoolGroup.RAIL,"ratio",PoolPhysics.DIAGONAL_TANGENT),
    QUICK_CUT_TANGENT("quick_cut_tangent",PoolGroup.RAIL,"ratio",PoolPhysics.QUICK_CUT_TANGENT),
    FAST_TANGENT("fast_tangent",PoolGroup.RAIL,"ratio",PoolPhysics.FAST_TANGENT),
    EARLY_NORMAL("early_normal",PoolGroup.RAIL,"ratio",PoolPhysics.EARLY_NORMAL),
    IMPACT_NORMAL("impact_normal",PoolGroup.RAIL,"ratio",PoolPhysics.IMPACT_NORMAL,.25..1.0),
    IMPACT_TANGENT("impact_tangent",PoolGroup.RAIL,"ratio",PoolPhysics.IMPACT_TANGENT,.25..1.0),
    SLOW_CUE_LIMIT("slow_cue_limit",PoolGroup.TRACKING,"H/s",PoolPhysics.SLOW_CUE_LIMIT),
    ROLL_GAP_MS("roll_gap_ms",PoolGroup.TRACKING,"ms",PoolPhysics.ROLL_GAP_MS.toDouble(),type=PoolNumber.INT),
    CONTACT_TOLERANCE("contact_tolerance",PoolGroup.COLLISION,"ratio",PoolPhysics.CONTACT_TOLERANCE),
    CORNER_WIDTH("corner_width",PoolGroup.POCKET,"H",PoolMouths.CORNER_WIDTH),
    SIDE_WIDTH("side_width",PoolGroup.POCKET,"H",PoolMouths.SIDE_WIDTH),
    ACTIVE_FRACTION("active_fraction",PoolGroup.TRACKING,"ratio",GaugeSample.ACTIVE_FRACTION),
    SQUARE_RETURN("square_return",PoolGroup.RAIL,"ratio",.56,.35.. .75),
    RELEASE_25("release_25",PoolGroup.LAUNCH,"H/s",.77,.60.. .83),
    RELEASE_30("release_30",PoolGroup.LAUNCH,"H/s",.849,.84..1.10),
    RELEASE_50("release_50",PoolGroup.LAUNCH,"H/s",1.498,1.11..2.0),
    RELEASE_75("release_75",PoolGroup.LAUNCH,"H/s",2.70,2.01..3.5),
    RELEASE_100("release_100",PoolGroup.LAUNCH,"H/s",5.26,3.51..6.0);

    val editable get()=range!=null
    fun value(input:PhysicsInput):Double=when(this) {
        SPEED -> input.k.speed
        DRAG -> input.k.drag
        CUSHION -> input.k.cushion
        RESTITUTION -> input.k.restitution
        SPIN -> input.k.spin
        else -> input.dynamics[this]
    }

    fun normalize(value:Double):Double {
        val bounds=requireNotNull(range) { "Read-only WP parameter: $id" }
        require(value.isFinite() && value in bounds) { "Invalid $id" }
        if (type==PoolNumber.INT) require(value==value.toInt().toDouble()) { "Expected integer: $id" }
        return value.rounded().also { require(it in bounds) }
    }

    fun edit(model:Model,value:Double):Model {
        if (!coefficient) return model.copy(dynamics=model.dynamics.with(this,value))
        val k=model.k
        val v=normalize(value)
        return model.copy(k=when(this) {
            SPEED -> k.copy(speed=v)
            DRAG -> k.copy(drag=v)
            CUSHION -> k.copy(cushion=v)
            RESTITUTION -> k.copy(restitution=v)
            SPIN -> k.copy(spin=v)
            else -> error("Missing channel binding for $id")
        })
    }

    companion object {
        val coefficients=entries.filter { it.coefficient }
        val writable=entries.filter { it.editable }
        val units=entries.joinToString(",") { "${it.id}=${it.unit}" }
        fun lookup(id:String)=requireNotNull(entries.find { it.id==id }) { "Unknown WP parameter: $id" }
    }
}
