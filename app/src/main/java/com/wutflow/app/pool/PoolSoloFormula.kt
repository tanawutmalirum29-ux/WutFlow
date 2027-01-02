package com.wutflow.app.pool

import kotlin.math.*

/** Primary isolated centre-strike model selected by owner. H is the
 * measured table height (nominally 1.27 m); x/y stay in the existing screen
 * coordinate system. Not evidence of the game's internal equations.
 * Manual WP preview/forecast use this primary profile for the isolated phase. */
internal object PoolSoloFormula {
    const val ID="wp-solo-si-2.0.0-candidate.5"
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
    private const val G=9.81
    private const val LIMIT=60.0
    private const val EPS=1e-9

    private fun lowWeight(power:Double):Double {
        val t=((power-LOW_END)/(HIGH_START-LOW_END)).coerceIn(0.0,1.0)
        return 1-t*t*(3-2*t)
    }
    fun speed(power:Double):Double {
        val p=power.coerceIn(0.0,1.0)
        val w=lowWeight(p)
        return (LOW_SPEED_SCALE*p.pow(LOW_POWER_EXPONENT)*w+
            VMAX_MS*p.pow(POWER_EXPONENT)*(1-w))/HEIGHT_M
    }
    fun slideDuration(power:Double):Double {
        val w=lowWeight(power)
        // Neutral launch loses 2/7 of translation while slip is resolved.
        // At very low pulls fixed .25 s previously nearly stopped the ball.
        val transition=(2.0/7)*speed(power)/(SLIDING*G/HEIGHT_M)
        return w*transition+(1-w)*SLIDE_SECONDS
    }
    fun rollLoss(power:Double):Double {
        val w=lowWeight(power)
        return (LOW_ROLLING*w+ROLLING*(1-w))*G/HEIGHT_M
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
        val radius=RADIUS_M/HEIGHT_M
        if(ball.p.x !in radius..(2-radius) || ball.p.y !in radius..(1-radius))return null
        var p=ball.p
        var v=V.direction(shot.angle)*speed(shot.power)
        val slideEnd=slideDuration(shot.power)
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
                val xHit=abs(dx-rail)<1e-7
                val yHit=abs(dy-rail)<1e-7
                if(xHit) {
                    val left=dir.x<0
                    p=V(if(left)radius else 2-radius,p.y)
                    val before=v
                    val flat=V(if(left)1.0 else -1.0,0.0)
                    val n=mouths.endNormal(p,dir,radius)?.takeIf{(v dot it)<0} ?: flat
                    v=v-n*((1+NORMAL)*(v dot n))
                    if((v dot flat)<=EPS)v=V(-before.x*NORMAL,before.y)
                    events+=Event(ms(t),Impact.CUSHION,0,if(left)0 else 1,p-n*radius,before,v)
                }
                if(yHit) {
                    val top=dir.y<0
                    p=V(p.x,if(top)radius else 1-radius)
                    val before=v
                    val flat=V(0.0,if(top)1.0 else -1.0)
                    val n=mouths.sideJaw(p,dir,radius)?.let{(p-it).unit()}?.takeIf{(v dot it)<0 && it.length()>.9} ?: flat
                    v=v-n*((1+NORMAL)*(v dot n))
                    if((v dot flat)<=EPS)v=V(before.x,-before.y*NORMAL)
                    events+=Event(ms(t),Impact.CUSHION,0,if(top)2 else 3,p-n*radius,before,v)
                }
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
