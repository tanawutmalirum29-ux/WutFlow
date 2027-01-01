package com.wutflow.app.pool

import org.junit.Assert.*
import org.junit.Test

class PracticePlacementTest {
    @Test fun measuredFiftyTwoPixelLiftConverges() {
        val lift=52.0/389.0
        val original=V(.35,.35)
        val goal=V(1.30,.60)
        val firstObserved=goal-V(0.0,lift)
        val corrected=PracticePlacement.correction(goal,goal,original,firstObserved)!!
        assertEquals(goal.x,corrected.x,1e-9)
        assertEquals(goal.y+lift,corrected.y,1e-9)
        val result=corrected-V(0.0,lift)
        assertTrue((result-goal).length()<=PracticePlacement.TOLERANCE)
        assertEquals(3,PracticePlacement.MAX_ATTEMPTS)
    }
    @Test fun rejectsNoMovementDeteriorationOrUnexplainedDisplacement() {
        val goal=V(1.20,.60); val before=V(.40,.40)
        assertNull(PracticePlacement.correction(goal,goal,before,before))
        assertNull(PracticePlacement.correction(goal,goal,V(1.20,.55),V(1.20,.80)))
        assertNull(PracticePlacement.correction(goal,goal,before,V(.80,.60)))
    }
    @Test fun rejectsBlockedCorrectionAndTableEdges() {
        val a=Reading(0,V(.40,.40),.025,.90)
        val b=Reading(1,V(1.20,.75),.025,.90)
        val balls=listOf(a,b); val holes=listOf(V(1.0,1.0))
        assertTrue(PracticePlacement.safe(V(1.2,.60),a,balls,holes))
        assertFalse(PracticePlacement.safe(V(1.2,.74),a,balls,holes))
        assertFalse(PracticePlacement.safe(V(1.2,.99),a,balls,holes))
        assertFalse(PracticePlacement.safe(V(1.0,.96),a,balls,holes))
    }
    @Test fun detectsUserMovementOfAnotherBall() {
        val a=Reading(0,V(.40,.40),.025,.90)
        val b=Reading(1,V(1.20,.75),.025,.90)
        val after=a.copy(center=V(1.2,.6))
        assertTrue(PracticePlacement.sameOtherBalls(listOf(a,b),listOf(after,b),0))
        assertFalse(PracticePlacement.sameOtherBalls(listOf(a,b),listOf(after,b.copy(center=V(1.2,.80))),0))
        assertFalse(PracticePlacement.sameOtherBalls(listOf(a,b),listOf(after),0))
    }
}
