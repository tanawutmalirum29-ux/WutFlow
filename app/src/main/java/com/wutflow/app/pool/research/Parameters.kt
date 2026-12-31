package com.wutflow.app.pool.research

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Descriptive spread only. Adjacent frames are correlated, so do not claim a population CI. */
internal class Moments {
    var n=0L
        private set
    var mean=0.0
        private set
    private var squares=0.0
    private var quality=0.0
    private var first=0L
    private var last=0L
    fun add(value:Double,confidence:Double,t:Long) {
        if (!value.isFinite() || !confidence.isFinite()) return
        if (n==0L) first=t
        last=t
        val delta=value-mean
        mean+=delta/++n
        squares+=delta*(value-mean)
        quality+=confidence.coerceIn(0.0,1.0)
    }
    val sd get()=if (n<2) null else sqrt(max(0.0,squares/(n-1)))
    fun summary()=json("sample_count" to n,"mean" to mean.takeIf { n>0 },"sd" to sd,
        "first_us" to first.takeIf { n>0 },"last_us" to last.takeIf { n>0 })
    val score get()=if (n==0L) 0.0 else (quality/n)*(n/(n+8.0))/(1+(sd ?: 0.0)/max(.0001,abs(mean)))
}

internal class Parameters {
    val radius=Moments()
    val speed=Moments()
    val ball=Moments()
    val cushion=Moments()
    val power=sortedMapOf<Int,Moments>()
    private val pockets=List(12) { Moments() }
    fun pocket(i:Int,x:Double,y:Double,t:Long) {
        pockets[2*i].add(x,1.0,t)
        pockets[2*i+1].add(y,1.0,t)
    }
    fun report():JSONObject {
        val data=JSONObject()
        fun record(name:String,m:Moments,unit:String,source:String,evidence:String,scope:String) {
            val known=m.n>0
            data.put(name,m.summary().put("value",if (known) m.mean else JSONObject.NULL)
                .put("source",if (known) source else "UNKNOWN").put("unit",unit)
                .put("confidence",m.score).put("error_margin",m.sd ?: JSONObject.NULL)
                .put("evidence",if (known) evidence else JSONObject.NULL)
                .put("scope",if (known) scope else "No eligible samples. $scope"))
        }
        record("ball_radius",radius,"H","MEASURED",Stream.POS.path,"Optical disk radius, detector scale limits apply")
        record("linear_velocity",speed,"H/s","MEASURED",Stream.VEL.path,"Mean moving speed. Vectors per interval in CSV")
        record("ball_restitution",ball,"ratio","INFERRED",Stream.HIT.path,"Apparent relative normal speed ratio, isolated resolved contacts")
        record("cushion_restitution",cushion,"ratio","INFERRED",Stream.BANK.path,"Apparent normal speed ratio away from pocket mouths")
        fun grouped(name:String,series:Map<String,Moments>,unit:String,file:String,scope:String) {
            val values=JSONObject()
            val errors=JSONObject()
            val count=series.values.sumOf { it.n }
            series.forEach { (key,m) ->
                values.put(key,m.summary().put("confidence",m.score))
                errors.put(key,m.sd ?: JSONObject.NULL)
            }
            data.put(name,json("source" to if (count>0) "MEASURED" else "UNKNOWN","unit" to unit,
                "value" to values.takeIf { count>0 },"sample_count" to count,
                "confidence" to (series.values.minOfOrNull { it.score } ?: 0.0),
                "error_margin" to errors.takeIf { count>0 },"evidence" to file.takeIf { count>0 },"scope" to scope))
        }
        grouped("power_to_velocity_curve",power.mapKeys { it.key.toString() },"H/s",Stream.SHOTS.path,
            "Observed gauge percent bins vs first interval speed. No interpolation or force calibration")
        grouped("pocket_geometry",pockets.indices.filter { pockets[it].n>0 }
            .associate { "${it/2}_${if (it%2==0) "x" else "y"}" to pockets[it] },"H",Stream.RAW.path,
            "Six visible centres in row order only. Mouth width and depth not independently identified")
        for ((name,why) in mapOf(
            "ball_mass" to "Impulse and mass scale are confounded",
            "angular_velocity" to "No persistent surface fiducial or rotation telemetry",
            "sliding_friction" to "Slip, spin, gravity and world scale unresolved",
            "rolling_friction" to "Cannot separate roll from slip or world scale",
            "static_friction" to "No applied load or breakaway force",
            "cushion_friction" to "Spin and tangential impulse confounded",
            "spin_decay" to "UI spin is not angular velocity",
            "cue_impulse" to "Unknown mass and contact duration",
            "physics_timestep" to "Capture clock is independent of solver clock",
            "collision_iterations" to "No solver telemetry",
            "sleep_threshold" to "Optical noise floor is not a solver threshold",
            "pocket_capture_threshold" to "Occlusion and disappearance do not identify a capture boundary"
        )) data.put(name,json("source" to "UNKNOWN","sample_count" to 0,"value" to null,
            "confidence" to 0.0,"error_margin" to null,"evidence" to null,"independently_identifiable" to false,"scope" to why))
        return data
    }
    fun confidence(values:JSONObject)=json("method" to
        "Heuristic quality * n/(n+8) / (1+SD/max(abs(mean),0.0001)). Group minimum. Not a probability. Error margin = sample SD, null below two observations. Does not include systematic error.",
        "parameters" to JSONObject().apply {
            for (key in values.keys()) {
                val v=values.getJSONObject(key)
                put(key,JSONObject().apply {
                    for (field in listOf("source","sample_count","confidence","error_margin","evidence","scope"))
                        put(field,v.get(field))
                })
            }
        })
}
