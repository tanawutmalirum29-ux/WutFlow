package com.wutflow.app.pool

import org.json.JSONObject
import kotlin.math.*

internal data class GridGoal(val zone:String,val point:V,val rim:V,val rail:Int,val percent:Int,
                             val reason:String) {
    fun angle(from:V)=((rim-from).degrees()+360)%360
    fun label()="$zone • $percent% • ${"%.1f".format(angle(point))}° • $reason"
}

/** Sufficient statistics are keyed by measured region, power and incidence.
 * Only GridJournal can supply observations from the live session. */
internal class GridBook(val state:JSONObject=JSONObject()) {
    private val cells=List(32){i->"${'A'+i%8}${i/8+1}"}
    private val levels=GridFit.levels
    private fun group(key:String)=state.optJSONObject(key) ?: JSONObject().also{state.put(key,it)}
    private val stats=group("stats")
    private val splits=group("split")
    private val equations=GridEquations(group("normal"))
    val refined get()=cells.filterTo(linkedSetOf()){splits.has(it)}
    val count get()=state.optInt("count")
    val fit get()=equations.solve()
    private fun leaves(cell:String)=if(splits.has(cell))List(4){"$cell.${it+1}"} else listOf(cell)
    private fun n(key:String)=stats.optJSONObject(key)?.optInt("n") ?: 0
    private fun mean(key:String)=stats.optJSONObject(key)?.optDouble("mean",.0) ?: .0
    private fun variance(key:String)=(stats.optJSONObject(key)?.optDouble("m2",.0) ?: .0)/max(1,n(key)-1)
    private fun add(key:String,x:Double) {
        val a=stats.optJSONObject(key) ?: JSONObject().also{stats.put(key,it)}
        val next=n(key)+1
        val d=x-mean(key)
        val m=mean(key)+d/next
        a.put("n",next).put("mean",m).put("m2",a.optDouble("m2",.0)+d*(x-m))
    }
    private fun enough(key:String)=n(key)>=3 && sqrt(variance(key)/n(key))<=.035
    private fun covered(cell:String)=leaves(cell).all{z->levels.indices.all{enough("$z/$it")}}
    // Expected variance reduction of a mean with one prior sample. Keep an
    // exploration floor for low variance cells with too few observations.
    private fun gain(key:String):Double {
        val count=n(key)+1.0
        return (1+min(8.0,variance(key)/.0025+abs(mean(key))/.10))/(count*(count+1))
    }

    private fun zone(board:BoardSurvey,p:V):String {
        val cell=requireNotNull(board.cell(p))
        if(!splits.has(cell))return cell
        val col=cell[0]-'A';val row=cell[1]-'1'
        val x=if(p.x<(board.columns[col]+board.columns[col+1])/2)0 else 1
        val y=if(p.y<(board.rows[row]+board.rows[row+1])/2)0 else 2
        return "$cell.${1+x+y}"
    }
    private fun incidence(rail:Int,heading:Double):Int {
        val d=V.direction(heading)
        return (abs(if(rail<2)d.x else d.y)*4).toInt().coerceIn(0,3)
    }
    private fun landmark(p:V,board:BoardSurvey)=board.pockets.indexOfFirst{(it-p).length()<.21}
    private fun frac(i:Int,k:Double)=(i*k)%1
    fun choose(board:BoardSurvey,radius:Double,retry:Int=0,model:Model?=null):GridGoal? {
        if(!board.supportsLab || done)return null
        val shortlist=mutableListOf<Pair<Double,GridGoal>>()
        var top=Double.NEGATIVE_INFINITY
        val seed=1+count+retry
        val safe=radius+.012
        for((index,cell) in cells.withIndex()) {
            val c=index%8;val r=index/8
            val width=board.columns[c+1]-board.columns[c]
            val height=board.rows[r+1]-board.rows[r]
            val zones=leaves(cell)
            val scale=if(zones.size==1)1.0 else .5
            for((j,z) in zones.withIndex()) {
                val i=seed+index*43+j*19
                val x=board.columns[c]+width*scale*(j%2+.07+.86*frac(i,.61803398875))
                val y=board.rows[r]+height*scale*(j/2+.07+.86*frac(i,.41421356237))
                val p=V(x.coerceIn(safe,2-safe),y.coerceIn(safe,1-safe))
                if(board.pockets.any{(it-p).length()<radius*3.3})continue
                for((b,range) in levels.withIndex()) {
                    val key="$z/$b"
                    val pct=range.maxBy{gain("power/${it/5}")+.002*frac(i+it*17,.754877666)}
                    val priority=if(enough(key))0.0 else 2.0
                    val boundary=c==0 || c==7 || r==0 || r==3
                    val origin=gain(key)*(if(landmark(p,board)>=0)1.6 else if(boundary)1.22 else 1.0)
                    for(rail in 0..3) {
                        // Alternate a general cushion and a shoulder of a pocket.
                        val k=i+rail*7+b*11
                        val span=if(rail<2)1 else 2
                        val distance=.105+.055*frac(k,.73205080757)
                        val u=when(k%4) {
                            0->distance
                            1->span-distance
                            2->if(span==2)1+if(k%8==2)distance else -distance else .5
                            else->.12+(span-.24)*frac(k,.30277563773)
                        }
                        val rim=when(rail) {
                            0->V(radius,u);1->V(2-radius,u);2->V(u,radius);else->V(u,1-radius)
                        }
                        val ray=rim-p
                        if(!PoolAutoAim.resolved(ray.length(),board.table.h) ||
                            board.pockets.any{(it-rim).length()<.105})continue
                        val angle=incidence(rail,ray.degrees())
                        val pocket=landmark(rim,board)
                        val reach=SoloPractice.nominal(pct*.01)*5/7
                        if(ray.length()<.15*SoloPractice.nominal(pct*.01))continue
                        val reaches=reach*reach/(2*PoolPhysics.ROLL_DRAG)>ray.length()
                        val bank=if(reaches)gain("bank/$rail/$angle")+
                            (if(pocket>=0)gain("mouth/$pocket") else .0) else .0
                        val needsBank=reaches && (n("bank/$rail/$angle")<3 || pocket>=0 && n("mouth/$pocket")<3)
                        val score=priority+origin+(if(needsBank).35 else .0)+.24*bank+.1*gain("power/${pct/5}")+
                            .08*gain("angle/${sector(ray.degrees())}")+.001*frac(k,.61803398875)
                        if(score>top) {
                            val reason=when {
                                z.length>2 -> "ตรวจช่องย่อยที่คลาดสูง"
                                pocket>=0 && reaches && n("mouth/$pocket")<3 -> "ขาดชิ่งใกล้หลุม ${pocket+1}"
                                n(key)<3 -> "ช่วง ${range.first}–${range.last}% มี ${n(key)}/3"
                                !enough(key) -> "ผลกระจายสูง"
                                else -> "ตรวจผลรุ่นใหม่"
                            }
                            shortlist+=score to GridGoal(z,p,rim,rail,pct,reason)
                            shortlist.sortByDescending{it.first}
                            if(shortlist.size>6)shortlist.removeAt(6)
                            if(shortlist.size==6)top=shortlist.last().first
                        }
                    }
                }
            }
        }
        // Avoid an expected scratch before moving the cue. These virtual
        // trials never update any count, residual or sufficient statistic.
        if(model==null)return shortlist.firstOrNull()?.second
        val active=fit
        return shortlist.firstOrNull{(_,g)->
            val trace=active.simulate(listOf(Ball(0,g.point,radius)),Shot(g.angle(g.point),g.percent*.01),
                model,board.pockets,recordPath=false)
            trace.stopped && trace.potted.isEmpty()
        }?.second
    }
    private fun sector(deg:Double)=(((deg+360)%360)/30).toInt()
    private fun mark(board:BoardSurvey,p:V,error:Double) {
        val cell=board.cell(p) ?: return
        if(error>.06)splits.put(cell,true)
    }

    // Score each fifth accepted observation out of sample against the model
    // frozen at the previous checkpoint. It never enters the fit equations.
    val validation get()=(count+1)%5==0
    private fun checkpoint():GridFit {
        val o=state.optJSONObject("reference") ?: return GridFit()
        return GridFit(List(4){o.getJSONArray("launch").getDouble(it)},o.getDouble("drag"),o.getInt("revision"))
    }
    // Also used by the host to seed statistics from the verified training
    // clip only, after its coefficients have been frozen.
    fun coverage(board:BoardSurvey,current:GridReplay) {
        require(board.supportsLab)
        val run=current.run
        val error=current.loss
        val pct=run.shot.power*100
        val z=zone(board,run.origin)
        add("$z/${GridFit.band(run.shot.power)}",error)
        add("power/${pct.toInt()/5}",error)
        add("angle/${sector(run.shot.angle)}",error)
        mark(board,run.origin,current.mean)
        for((i,hit) in run.banks.withIndex()) {
            val p=hit.sample.p
            if(!hit.resolved) {
                mark(board,p,current.errors[run.path.indexOf(hit.sample)])
                continue
            }
            val miss=(current.angles[i] ?: 180.0)/180
            val local=current.errors[run.path.indexOf(hit.sample)]
            add("bank/${hit.rail}/${incidence(hit.rail,hit.incoming)}",miss)
            val hole=landmark(p,board)
            if(hole>=0)add("mouth/$hole",miss)
            mark(board,p,max(miss,local))
        }
    }
    fun record(board:BoardSurvey,base:GridReplay,current:GridReplay) {
        val run=base.run
        require(board.supportsLab && run===current.run && current.fit==fit && base.fit==GridFit())
        coverage(board,current)
        if(validation) {
            val previous=GridReplay(run,checkpoint())
            add("delta",previous.loss-current.loss)
            for((name,result) in listOf("before" to base,"after" to current)) {
                add(name,result.mean)
                if(result.missed)add("$name.miss",1.0) else add("$name.stop",result.stop)
                result.angles.forEachIndexed{i,a->if(run.banks[i].resolved)add("$name.bank",a ?: 180.0)}
                result.postBank.filterNotNull().forEach{add("$name.post",it)}
            }
            if(n("delta")>=16) {
                // Equivalence margin in H, two one-sided 5% tests (15 df).
                // A large regression must not be interpreted as a plateau.
                val upper=abs(mean("delta"))+1.753*sqrt(variance("delta")/n("delta"))
                if(fit.revision>checkpoint().revision)state.put("upper",upper) else state.remove("upper")
                state.put("reference",fit.json())
                stats.remove("delta")
            }
        } else equations.observe(base)
        state.put("count",count+1)
    }
    private val coveredAll get()=cells.all(::covered) && (0..5).all{n("mouth/$it")>=3} &&
        (0..3).all{r->(0..3).all{n("bank/$r/$it")>=3}}
    val done get()=state.optDouble("upper",Double.POSITIVE_INFINITY)<.01 && n("delta")==0 && coveredAll
    fun report():String {
        val (ready,missing)=cells.partition(::covered)
        fun metric(key:String)=if(n(key)==0)"–" else "%.3f".format(mean(key))
        fun names(list:List<String>)=list.joinToString(" ").ifEmpty{"–"}
        val bands=levels.mapIndexed{b,r->
            val need=cells.flatMap(::leaves).filterNot{enough("$it/$b")}
            "${r.first}–${r.last}% ขาด ${names(need)}"
        }
        val holes=(0..5).filter{n("mouth/$it")<3}.map{(it+1).toString()}
        return listOf("คลิปตั้งต้น ${state.optInt("seed")} • ยืนยันสด $count ช็อต • ครบ ${ready.size}/32 • แบ่งย่อย ${refined.size}",
            "ครบ ${names(ready)}","ยังขาด ${names(missing)}","ขาดชิ่งใกล้หลุม ${names(holes)}",
            "ทดสอบสด ${n("after")} ช็อต • เดิม → รุ่น ${fit.revision}",
            "ทาง (H) ${metric("before")} → ${metric("after")} • หยุด (H) ${metric("before.stop")} → ${metric("after.stop")}",
            "มุมชิ่ง (°) ${metric("before.bank")} → ${metric("after.bank")} • ทายลงหลุม/ไม่หยุด ${n("before.miss")} → ${n("after.miss")}",
            "หลังชิ่ง 250 ms (H) ${metric("before.post")} → ${metric("after.post")}",
            if(done)"ครบและผลเริ่มคงที่" else state.optString("next","รอวัดโต๊ะจริง")
        ).plus(bands).joinToString("\n")
    }
}
