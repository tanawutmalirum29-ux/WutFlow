package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test

class RecordingOfferGateTest {
    @Test fun noRecordingOrFailedClipNeverOffersOldGalleryVideo(){
        val g=RecordingOfferGate<Any,String>()
        val old=Any(); val current=Any()
        g.start(old,true)
        g.start(current,false)
        assertNull(g.published(old,"old.mp4"))
        assertNull(g.stopped(current))
        assertNull(g.published(current,"old.mp4"))
        g.start(current,true)
        assertNull(g.stopped(current))
        assertNull(g.published(current,null))
    }
    @Test fun stopFirstThenVerifiedClipOffersOnce(){
        val g=RecordingOfferGate<Any,String>();val session=Any()
        g.start(session,true)
        assertNull(g.stopped(session))
        assertEquals("today.mp4",g.published(session,"today.mp4"))
        assertNull(g.published(session,"today.mp4"))
        assertNull(g.stopped(session))
    }
    @Test fun successfulMovieBeforeStopDoesNotOfferUntilStop(){
        val g=RecordingOfferGate<Any,String>();val session=Any()
        g.start(session,true)
        assertNull(g.published(session,"clip.mp4"))
        assertEquals("clip.mp4",g.stopped(session))
    }
    @Test fun laterSessionSupersedesDelayedPublication(){
        val g=RecordingOfferGate<Any,String>();val old=Any();val next=Any()
        g.start(old,true);g.stopped(old)
        g.start(next,true)
        assertNull(g.published(old,"prior.mp4"))
        assertNull(g.stopped(next))
        assertEquals("new.mp4",g.published(next,"new.mp4"))
    }

    @Test fun trainingReportIsSentOnlyWithThisVerifiedClipAfterExplicitChoice() {
        val choice=RecordingChoice<Any>()
        val item=Any()
        var uploads=0
        val submit:(Any)->Unit={ assertSame(item,it);uploads++ }
        choice.offer(null)
        choice.choose(item,true,submit)
        choice.offer(item)
        choice.choose(item,false,submit)
        choice.choose(item,true,submit)
        assertNull(choice.clip)
        assertEquals(0,uploads)
        choice.offer(item)
        choice.choose(Any(),true,submit)
        choice.choose(item,true,submit)
        choice.choose(item,true,submit)
        assertEquals(1,uploads)
        choice.finished(true)
        assertSame(item,choice.clip)
        choice.choose(item,true,submit)
        choice.finished(false)
        choice.choose(item,true,submit)
        assertEquals(2,uploads)
        assertNull(choice.clip)
    }
}
