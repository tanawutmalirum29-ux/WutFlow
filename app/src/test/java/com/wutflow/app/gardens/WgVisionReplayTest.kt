package com.wutflow.app.gardens

import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Optional private replay. Original user screenshots are not checked into the repo. */
class WgVisionReplayTest {
    @Test fun suppliedScreens() {
        val path=System.getenv("WG_REPLAY_DIR")
        assumeTrue("Set WG_REPLAY_DIR to the authorized local screenshots", path!=null)
        val dir=File(path!!)
        val samples=mapOf("prep.jpg" to WgScene.LEVEL_PREP,"board.jpg" to WgScene.BOARD,
            "armed.jpg" to WgScene.BOARD,"rainbow.jpg" to WgScene.COIN_CONFIRM,
            "darts.jpg" to WgScene.OUT_OF_DARTS,"continue.jpg" to WgScene.OUT_OF_MOVES,"victory.jpg" to WgScene.VICTORY)
        for((name,expected) in samples){
            val im=ImageIO.read(File(dir,name));val pixels=im.getRGB(0,0,im.width,im.height,null,0,im.width)
            val vision=WgVision()
            val first=vision.observe(im.width,im.height,pixels,"com.playrix.gardenscapes",1)
            assertEquals(name,expected,first.scene)
            assertFalse(first.stable)
            val next=vision.observe(im.width,im.height,pixels,"com.playrix.gardenscapes",2)
            assertTrue(name,next.stable)
            assertTrue(next.controls.all{(k,p)->next.controlBounds[k]?.let{ b->p.x in b.left..b.right && p.y in b.top..b.bottom }==true})
            if(name=="board.jpg"){assertEquals(21,next.moves);assertEquals(2,next.darts);assertTrue(next.board.size>=10)}
            if(name=="armed.jpg")assertTrue(next.dartArmed)
            if(name=="continue.jpg"){assertEquals(0,next.moves);assertEquals(900,next.price);assertEquals(WgCurrency.COINS,next.currency)}
            if(name=="rainbow.jpg"){assertEquals(900,next.price);assertEquals(WgCurrency.COINS,next.currency)}
            if(name=="darts.jpg"){assertEquals(3900,next.price);assertEquals(WgCurrency.COINS,next.currency)}
            vision.reset()
            assertFalse(vision.observe(im.width,im.height,pixels,"com.playrix.gardenscapes",3).stable)
        }
    }
}
