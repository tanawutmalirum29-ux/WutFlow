package com.wutflow.app.pool

import kotlin.math.*

/** Primary isolated centre-strike model selected by owner. H is the
 * measured table height (nominally 1.27 m); x/y stay in the existing screen
 * coordinate system. Not evidence of the game's internal equations.
 * Manual WP preview/forecast use this primary profile for the isolated phase. */
internal object PoolSoloFormula {
    const val ID="wp-solo-si-2.0.0-candidate.8"
    const val HEIGHT_M=1.27
    const val RADIUS_M=.028575
    const val VMAX_MS=9.08
    const val POWER_EXPONENT=1.65
    const val SLIDING=.20
    const val ROLLING=.0115
    const val SLIDE_SECONDS=.25
    const val NORMAL=.78
    // Fit only on the six independently measured 13.51–24.83% shots in
    // the 128 s session; 30 s session held outside the fit. SI scale is
    // nominal, not a measurement of the game's physical table.
    const val LOW_SPEED_SCALE=5.25751456
    const val LOW_POWER_EXPONENT=1.20261157
    const val LOW_ROLLING=.0113
    const val LOW_END=.25
    const val HIGH_START=.40
    // 50.14521% calibration, four fit shots + one untouched shot.
    // Speed is H/s; the metre scale is nominal. Preserve <=40% and >=75%.
    const val MID_POWER=.5014521
    const val MID_SPEED_H=1.68243911
    const val MID_SLIDE=.31490752
    const val MID_ROLL_H=.09585747
    const val MID_NORMAL=.51853998
    const val MID_TANGENT=.92981666
    const val MID_SLIP_NORMAL=.85
    const val MID_SLIP_TANGENT=.65
    const val MID_END=.75
    // 74.71889% isolated-cue recalibration: 22 complete real shots,
    // 4 shots from a held-out angular family; previous 3 shots weighted as guard.
    // Keep <=60% exactly; 100% remains baseline pending measured trials.
    private const val HI_START=.60
    private const val HI_PEAK=.7471889
    private const val HI_END=1.0
    private const val HI_SPEED=3.079863394
    private const val HI_SLIDE=0.549361359
    private const val HI_ROLL=0.079669042
    private const val HI_N=0.485658612
    private const val HI_T=0.934354041
    private const val HI_SN=0.759760696
    private const val HI_ST=0.735175973
    private fun highWeight(p:Double):Double {
        val x=if(p<=HI_PEAK)(p-HI_START)/(HI_PEAK-HI_START) else (HI_END-p)/(HI_END-HI_PEAK)
        val t=x.coerceIn(0.0,1.0)
        return t*t*(3-2*t)
    }
        private const val HI_N_INC=-0.207803957
    private const val HI_N_SPEED=0.156529544
    private const val HI_T_INC=-0.258567374
    private const val HI_T_SPEED=-0.191900544
    private const val G=9.81
    private fun midWeight(p:Double):Double {
        val x=if(p<=MID_POWER)(p-HIGH_START)/(MID_POWER-HIGH_START)
            else (MID_END-p)/(MID_END-MID_POWER)
        val t=x.coerceIn(0.0,1.0)
        return t*t*(3-2*t)
    }
    private fun baseHighSpeed(p:Double)=VMAX_MS*p.pow(POWER_EXPONENT)/HEIGHT_M
    private fun mix(a:Double,b:Double,w:Double)=a+(b-a)*w
    private const val LIMIT=60.0
    private const val EPS=1e-9

    private fun lowWeight(power:Double):Double {
        val t=((power-LOW_END)/(HIGH_START-LOW_END)).coerceIn(0.0,1.0)
        return 1-t*t*(3-2*t)
    }
    private fun priorSpeed(power:Double):Double {
        val p=power.coerceIn(0.0,1.0)
        val w=lowWeight(p)
        // Piecewise linear speed anchors prevent a non-monotone power curve.
        if(p>HIGH_START && p<MID_END) {
            return if(p<=MID_POWER) mix(baseHighSpeed(HIGH_START),MID_SPEED_H,(p-HIGH_START)/(MID_POWER-HIGH_START))
            else mix(MID_SPEED_H,baseHighSpeed(MID_END),(p-MID_POWER)/(MID_END-MID_POWER))
        }
        return (LOW_SPEED_SCALE*p.pow(LOW_POWER_EXPONENT)*w+
            VMAX_MS*p.pow(POWER_EXPONENT)*(1-w))/HEIGHT_M
    }
    fun speed(power:Double):Double {
        val p=power.coerceIn(0.0,1.0)
        return if(p>HI_START && p<HI_END) {
            if(p<=HI_PEAK)mix(priorSpeed(HI_START),HI_SPEED,(p-HI_START)/(HI_PEAK-HI_START))
            else mix(HI_SPEED,priorSpeed(HI_END),(p-HI_PEAK)/(HI_END-HI_PEAK))
        } else priorSpeed(p)
    }
    fun slideDuration(power:Double):Double {
        val w=lowWeight(power)
        // Neutral launch loses 2/7 of translation while slip is resolved.
        // At very low pulls fixed .25 s previously nearly stopped the ball.
        val transition=(2.0/7)*speed(power)/(SLIDING*G/HEIGHT_M)
        return mix(mix(w*transition+(1-w)*SLIDE_SECONDS,MID_SLIDE,midWeight(power)),HI_SLIDE,highWeight(power))
    }
    fun rollLoss(power:Double):Double {
        val w=lowWeight(power)
        return mix(mix((LOW_ROLLING*w+ROLLING*(1-w))*G/HEIGHT_M,MID_ROLL_H,midWeight(power)),HI_ROLL,highWeight(power))
    }
    fun applicable(balls:List<Ball>,shot:Shot,model:Model,holes:List<V>):Boolean =
        balls.size==1 && balls[0].id==0 && shot.spin==V.ZERO && shot.power in .0..1.0 &&
            model.practice==null && PoolMouths.read(holes)?.recessed==true

    /** Exact constant-deceleration legs rather than allocating 500 ticks
     * per second. Samples every 50 ms plus exact rail/stop events. The
     * stated normal-only restitution does NOT preserve a mirror angle. */
    fun playOrNull(balls:List<Ball>,shot:Shot,model:Model,holes:List<V>):Trace? {
        if(!applicable(balls,shot,model,holes))return null
        val ball=balls.single()
        val mouths=requireNotNull(PoolMouths.read(holes))
        val mw=midWeight(shot.power)
        val hw=highWeight(shot.power)
        val radius=mix(mix(RADIUS_M/HEIGHT_M,ball.radius.coerceIn(.023,.035),mw),ball.radius.coerceIn(.023,.035),hw)
        if(ball.p.x !in radius..(2-radius) || ball.p.y !in radius..(1-radius))return null
        var p=ball.p
        var v=V.direction(shot.angle)*speed(shot.power)
        var slideEnd=slideDuration(shot.power)
        val rollingLoss=rollLoss(shot.power)
        var t=0.0
        var nextSample=.05
        val path=mutableListOf(Sample(0,0,p,v))
        val events=mutableListOf<Event>()
        fun ms(time:Double)=(1000*time).roundToInt()
        fun sample(time:Double,point:V,velocity:V) {
            val stamp=ms(time)
            if(path.last().ms==stamp)path[path.lastIndex]=Sample(stamp,0,point,velocity)
            else path+=Sample(stamp,0,point,velocity)
        }
        while(v.length()>EPS && t<LIMIT && events.size<128) {
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            val speed=v.length();val dir=v.unit(speed)
            val initial=t<slideEnd-EPS
            val loss=if(initial)SLIDING*G/HEIGHT_M else rollingLoss
            val phase=min(speed/loss,if(initial)slideEnd-t else LIMIT-t)
            fun distance(x:Double,dx:Double,max:Double)=when {
                dx>EPS -> (max-radius-x)/dx
                dx< -EPS -> (radius-x)/dx
                else -> Double.POSITIVE_INFINITY
            }
            val dx=distance(p.x,dir.x,2.0).coerceAtLeast(0.0)
            val dy=distance(p.y,dir.y,1.0).coerceAtLeast(0.0)
            val rail=min(dx,dy)
            val travel=speed*phase-.5*loss*phase*phase
            val hits=rail<=travel+EPS && rail.isFinite()
            val step=if(hits) (2*rail/(speed+sqrt(max(0.0,speed*speed-2*loss*rail)))).coerceIn(0.0,phase) else phase
            while(nextSample<t+step-EPS) {
                val dt=nextSample-t
                sample(nextSample,p+dir*(speed*dt-.5*loss*dt*dt),dir*max(0.0,speed-loss*dt))
                nextSample+=.05
            }
            p+=dir*(speed*step-.5*loss*step*step)
            t+=step
            v=dir*max(0.0,speed-loss*step)
            if(hits && v.length()>EPS) {
                // Reuse detected pocket geometry, including bevel normals.
                // Apply this formula to every cushion; never substitute the old solo solver.
                val entry=mouths.entry(p,dir,radius)
                if(entry>=0) {
                    events+=Event(ms(t),Impact.POCKET,0,entry,p,v,V.ZERO)
                    sample(t,p,V.ZERO)
                    return Trace(path,events,listOf(ball.copy(p=p)),setOf(0),ms(t),true)
                }
                // A rail reached during initial slip has a continuous correction.
                val slipFraction=(1-t/max(EPS,slideEnd)).coerceIn(0.0,1.0)
                val normal=mix(mix(NORMAL,mix(MID_NORMAL,MID_SLIP_NORMAL,slipFraction),mw),mix(HI_N,HI_SN,slipFraction),hw)
                val tangent=mix(mix(1.0,mix(MID_TANGENT,MID_SLIP_TANGENT,slipFraction),mw),mix(HI_T,HI_ST,slipFraction),hw)
                fun reflect(incoming:V,n:V):V {
                    val mag=incoming.length()
                    val inc=if(mag>EPS)abs(incoming dot n)/mag else .65
                    val speedRatio=mag/HI_SPEED
                    val nn=(normal+hw*(HI_N_INC*(inc-.65)+HI_N_SPEED*(speedRatio-.5))).coerceIn(.2,.99)
                    val tt=(tangent+hw*(HI_T_INC*(inc-.65)+HI_T_SPEED*(speedRatio-.5))).coerceIn(.45,1.0)
                    return incoming*tt-n*((nn+tt)*(incoming dot n))
                }
                val xHit=abs(dx-rail)<1e-7
                val yHit=abs(dy-rail)<1e-7
                if(xHit) {
                    val left=dir.x<0
                    p=V(if(left)radius else 2-radius,p.y)
                    val before=v
                    val flat=V(if(left)1.0 else -1.0,0.0)
                    val n=mouths.endNormal(p,dir,radius)?.takeIf{(v dot it)<0} ?: flat
                    v=reflect(v,n)
                    if((v dot flat)<=EPS)v=V(-before.x*normal,before.y*tangent)
                    events+=Event(ms(t),Impact.CUSHION,0,if(left)0 else 1,p-n*radius,before,v)
                }
                if(yHit) {
                    val top=dir.y<0
                    p=V(p.x,if(top)radius else 1-radius)
                    val before=v
                    val flat=V(0.0,if(top)1.0 else -1.0)
                    val n=mouths.sideJaw(p,dir,radius)?.let{(p-it).unit()}?.takeIf{(v dot it)<0 && it.length()>.9} ?: flat
                    v=reflect(v,n)
                    if((v dot flat)<=EPS)v=V(before.x*tangent,-before.y*normal)
                    events+=Event(ms(t),Impact.CUSHION,0,if(top)2 else 3,p-n*radius,before,v)
                }
                // At measured mid power, the first cushion ends the launch-slip phase.
                if(t<slideEnd)slideEnd=mix(mix(slideEnd,t,mw),t,hw)
                sample(t,p,v)
            }
            if(nextSample<=t+EPS)nextSample=t+.05
            if(step<=EPS && !hits)return null
        }
        if(v.length()>EPS)return null
        sample(t,p,V.ZERO)
        return Trace(path,events,listOf(ball.copy(p=p)),emptySet(),ms(t),true)
    }
}
