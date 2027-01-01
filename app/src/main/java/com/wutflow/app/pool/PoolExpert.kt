package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/** The compact WP-only regressor learns from measured physical coefficients,
 * never from a predicted endpoint or a simulated experiment. Three weights
 * per output: bias, rolling speed and angle of incidence. */
internal enum class ExpertKind(val low:Double,val high:Double) {
    DRAG(.025,.25), NORMAL(.25,1.0), TANGENT(.25,1.0)
}
internal data class ExpertExample(val kind:ExpertKind,val ball:Int,val speed:Double,
                                  val incidence:Double,val measured:Double) {
    val key get()=kind.name+if(ball==0) ":cue" else ":object"
    fun features()=doubleArrayOf(1.0,(speed/.5).coerceIn(0.0,1.0),incidence.coerceIn(0.0,1.0))
    fun json()=JSONObject().put("kind",kind.name).put("ball",ball).put("speed",speed.rounded())
        .put("incidence",incidence.rounded()).put("measured",measured.rounded())
    fun valid()=ball in 0..15 && speed.isFinite() && speed in .03..1.5 &&
        incidence in 0.0..1.0 && measured in kind.low..kind.high
}
internal data class ExpertWeights(val weights:DoubleArray,val train:Int,val holdout:Int,
                                  val oldRmse:Double,val newRmse:Double)
internal class PoolExpertModel(learned:Map<String,ExpertWeights> = emptyMap()) {
    // Keep a trainer or caller from mutating a published prediction snapshot.
    private val learned=learned.mapValues { (_,output) -> output.copy(weights=output.weights.copyOf()) }
    private fun base(kind:ExpertKind,ball:Int,signedCushion:Double)=when(kind) {
        ExpertKind.DRAG -> PoolPhysics.ROLL_DRAG
        ExpertKind.NORMAL -> if(ball==0) PoolPhysics.CUE_ROLL_RAIL_NORMAL else signedCushion
        ExpertKind.TANGENT -> if(ball==0) PoolPhysics.CUE_ROLL_RAIL_TANGENT else 1.0
    }
    fun predict(kind:ExpertKind,ball:Int,speed:Double,incidence:Double,signedCushion:Double):Double {
        val sample=ExpertExample(kind,ball,speed,incidence,0.0)
        val w=learned[sample.key]?.weights ?: return base(kind,ball,signedCushion)
        val x=sample.features()
        return x.indices.sumOf { x[it]*w[it] }.coerceIn(kind.low,kind.high)
    }
    fun has(kind:ExpertKind,ball:Int)=learned.containsKey(kind.name+if(ball==0) ":cue" else ":object")
    val activeOutputs get()=learned.size
}

/** A 3x3 ridge sufficient-statistics learner. Both partitions retain all
 * their observations as sums; no screen pixels or arbitrary history cap.
 * Only the held-out session gate can replace a coefficient. */
internal class PoolExpertTrainer(private val state:JSONObject=JSONObject()) {
    private class Stats(val a:DoubleArray=DoubleArray(9),val b:DoubleArray=DoubleArray(3),
                        var yy:Double=0.0,var n:Int=0) {
        fun accept(x:DoubleArray,y:Double) {
            for(i in 0..2) { b[i]+=x[i]*y; for(j in 0..2) a[3*i+j]+=x[i]*x[j] }
            yy+=y*y;n++
        }
        fun rmse(w:DoubleArray):Double {
            if(n==0)return Double.POSITIVE_INFINITY
            var s=yy-2*w.indices.sumOf { w[it]*b[it] }
            for(i in 0..2)for(j in 0..2)s+=w[i]*a[3*i+j]*w[j]
            return sqrt((s/n).coerceAtLeast(0.0))
        }
        fun fit(prior:Double):DoubleArray? {
            val m=Array(3) { i->DoubleArray(4){j->if(j==3)b[i] else a[3*i+j]} }
            val reg=doubleArrayOf(2.0,8.0,8.0)
            for(i in 0..2)m[i][i]+=reg[i]
            m[0][3]+=reg[0]*prior
            for(i in 0..2) {
                val pivot=(i..2).maxBy { abs(m[it][i]) }
                val tmp=m[i];m[i]=m[pivot];m[pivot]=tmp
                if(abs(m[i][i])<1e-9)return null
                val d=m[i][i];for(j in i..3)m[i][j]/=d
                for(k in 0..2) if(k!=i){val f=m[k][i];for(j in i..3)m[k][j]-=f*m[i][j]}
            }
            return DoubleArray(3){m[it][3]}.takeIf { it.all(Double::isFinite) }
        }
        fun json()=JSONObject().put("a",JSONArray(a.toList())).put("b",JSONArray(b.toList())).put("yy",yy).put("n",n)
        companion object {
            fun read(o:JSONObject?)=if(o==null)Stats() else Stats(
                DoubleArray(9){o.getJSONArray("a").getDouble(it)},DoubleArray(3){o.getJSONArray("b").getDouble(it)},
                o.getDouble("yy"),o.getInt("n"))
        }
    }
    fun accept(session:String,examples:List<ExpertExample>,signedCushion:Double):JSONObject {
        require(session.isNotBlank())
        val holdout=(session.hashCode() and 3)==0
        for((key,group) in examples.filter { it.valid() }.groupBy { it.key }) {
            // One contribution per shot and output so adjacent frames and
            // multiple moving balls do not manufacture independent examples.
            val x=DoubleArray(3){i->group.map { it.features()[i] }.average()}
            val y=group.map { it.measured }.average()
            val item=state.optJSONObject(key) ?: JSONObject().also { state.put(key,it) }
            val partition=if(holdout)"test" else "train"
            val stats=Stats.read(item.optJSONObject(partition))
            stats.accept(x,y);item.put(partition,stats.json())
            val sessions=item.optJSONObject(partition+"_sessions") ?: JSONObject().also { item.put(partition+"_sessions",it) }
            sessions.put(session,true)
            val train=Stats.read(item.optJSONObject("train"));val test=Stats.read(item.optJSONObject("test"))
            val first=group.first()
            val prior=PoolExpertModel().predict(first.kind,first.ball,first.speed,first.incidence,signedCushion)
            // Evidence floor, not a training count cap. Keep receiving data;
            // do not claim accuracy from a single development session.
            if(train.n<8 || test.n<4 || (item.optJSONObject("train_sessions")?.length()?:0)<2)continue
            val w=train.fit(prior) ?: continue
            val baseError=test.rmse(doubleArrayOf(prior,0.0,0.0))
            val old=item.optJSONArray("weights")?.let { DoubleArray(3){i->it.getDouble(i)} }
            val currentError=old?.let(test::rmse) ?: baseError
            val error=test.rmse(w)
            if(error<baseError*.98 && error<currentError) {
                item.put("weights",JSONArray(w.toList())).put("base_rmse",baseError)
                    .put("rmse",error).put("train_n",train.n).put("test_n",test.n)
            } else if(old!=null && currentError>=baseError) item.remove("weights")
        }
        return state
    }
    fun exampleCount():Int {
        var n=0
        for(k in state.keys()) {
            val o=state.getJSONObject(k)
            n+=Stats.read(o.optJSONObject("train")).n+Stats.read(o.optJSONObject("test")).n
        }
        return n
    }
    fun model():PoolExpertModel {
        val outputs=mutableMapOf<String,ExpertWeights>()
        for(k in state.keys()) {
            val o=state.getJSONObject(k)
            val w=o.optJSONArray("weights") ?: continue
            if(w.length()!=3)continue
            val weights=DoubleArray(3){w.getDouble(it)}
            if(weights.all(Double::isFinite))outputs[k]=ExpertWeights(weights,o.getInt("train_n"),o.getInt("test_n"),o.getDouble("base_rmse"),o.getDouble("rmse"))
        }
        return PoolExpertModel(outputs)
    }
}
