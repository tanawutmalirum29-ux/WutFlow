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
            "darts.jpg" to WgScene.OUT_OF_DARTS,"continue.jpg" to WgScene.OUT_OF_MOVES,"victory.jpg" to WgScene.VICTORY,
            "prep-unlimited.jpg" to WgScene.LEVEL_PREP,"prep-selected.jpg" to WgScene.LEVEL_PREP,
            "home.jpg" to WgScene.HOME)
        for((name,expected) in samples){
            val im=ImageIO.read(File(dir,name));val pixels=im.getRGB(0,0,im.width,im.height,null,0,im.width)
            val vision=WgVision()
            val first=vision.observe(im.width,im.height,pixels,"com.playrix.gardenscapes",1)
            assertEquals(name,expected,first.scene)
            assertFalse(first.stable)
            val next=vision.observe(im.width,im.height,pixels,"com.playrix.gardenscapes",2)
            assertTrue(name,next.stable)
            assertTrue(next.controls.all{(k,p)->next.controlBounds[k]?.let{ b->p.x in b.left..b.right && p.y in b.top..b.bottom }==true})
            if(name=="home.jpg"){assertEquals(19002,next.level);assertNotNull(next.controls[WgControl.START])}
            if(name=="prep-unlimited.jpg"){
                assertEquals(setOf(2),next.selectedBoosters)
                assertEquals(mapOf(1 to 0,3 to 0),next.boosterPrices)
            }
            if(name=="prep-selected.jpg"){
                assertEquals(setOf(1,2,3),next.selectedBoosters)
                assertTrue(next.boosterPrices.isEmpty())
            }
            if(name=="prep.jpg"){
                assertTrue(next.selectedBoosters.isEmpty())
                assertEquals(mapOf(1 to 0,3 to 0),next.boosterPrices)
            }
            if(name=="board.jpg"){assertEquals(21,next.moves);assertEquals(2,next.darts);assertTrue(next.board.size>=10)}
            if(name=="armed.jpg")assertTrue(next.dartArmed)
            if(name=="continue.jpg"){assertEquals(0,next.moves);assertEquals(900,next.price);assertEquals(WgCurrency.COINS,next.currency)}
            if(name=="rainbow.jpg"){assertEquals(900,next.price);assertEquals(WgCurrency.COINS,next.currency)}
            if(name=="darts.jpg"){assertEquals(3900,next.price);assertEquals(WgCurrency.COINS,next.currency)}
            vision.reset()
            assertFalse(vision.observe(im.width,im.height,pixels,"com.playrix.gardenscapes",3).stable)
        }
    }
    @Test fun realBoosterStatesNeverRetapAutoSelectedTile() {
        val path=System.getenv("WG_REPLAY_DIR")
        assumeTrue("Set WG_REPLAY_DIR for private paired reference images", path!=null)
        val before=ImageIO.read(File(path!!,"prep-unlimited.jpg"))
        val after=ImageIO.read(File(path,"prep-selected.jpg"))
        assertEquals(before.width,after.width)
        assertEquals(before.height,after.height)
        val w=before.width; val h=before.height
        val original=before.getRGB(0,0,w,h,null,0,w)
        val selected=after.getRGB(0,0,w,h,null,0,w)
        val v=WgVision(); val engine=WgEngine()
        fun observe(px:IntArray,id:Long)=v.observe(w,h,px,WgEngine.PACKAGE,id)
        assertNull(engine.step(observe(original,1)).action)
        val ready=observe(original,2)
        assertEquals(WgControl.BOOSTER_1,engine.step(ready).action?.control)
        // Synthetic intermediate assembled only from the actual paired private images.
        // Bounds come from detected first tile. Select the first only, while leaving
        // the auto-selected center and owned third unchanged.
        val mixed=original.copyOf()
        val b=ready.controlBounds.getValue(WgControl.BOOSTER_1)
        val x0=(b.left*w).toInt()-4;val x1=((b.right+(b.right-b.left)*.30)*w).toInt()
        val y0=(b.top*h).toInt()-4;val y1=((b.bottom+(b.bottom-b.top)*.20)*h).toInt()
        for(y in y0 until y1)System.arraycopy(selected,y*w+x0,mixed,y*w+x0,x1-x0)
        assertNull(engine.step(observe(mixed,3)).action)
        val mid=observe(mixed,4)
        assertEquals(setOf(1,2),mid.selectedBoosters)
        assertEquals(WgControl.BOOSTER_3,engine.step(mid).action?.control)
        assertNull(engine.step(observe(selected,5)).action)
        val all=observe(selected,6)
        assertEquals(setOf(1,2,3),all.selectedBoosters)
        assertEquals(WgControl.PLAY,engine.step(all).action?.control)
    }

    @Test fun greenWithoutInfinityOrCheckDoesNotAuthorizePlay() {
        val path=System.getenv("WG_REPLAY_DIR")
        assumeTrue("Set WG_REPLAY_DIR for private paired reference images", path!=null)
        val im=ImageIO.read(File(path!!,"prep-selected.jpg"))
        val w=im.width;val h=im.height;val pixels=im.getRGB(0,0,w,h,null,0,w)
        val v=WgVision()
        val ready=v.observe(w,h,pixels,WgEngine.PACKAGE,1)
        val b=ready.controlBounds.getValue(WgControl.BOOSTER_2)
        // Mask the center badge only with a solid green taken from the tile itself.
        // Tests positive glyph evidence, not just color or old remembered selection.
        val x0=(b.left*w+(b.right-b.left)*w*.64).toInt(); val x1=(b.right*w).toInt()+4
        val y0=(b.top*h+(b.bottom-b.top)*h*.65).toInt(); val y1=(b.bottom*h).toInt()+4
        val fill=pixels[((b.top+(b.bottom-b.top)*.3)*h).toInt()*w+((b.left+(b.right-b.left)*.08)*w).toInt()]
        val masked=pixels.copyOf()
        for(y in y0 until y1)for(x in x0 until x1)masked[y*w+x]=fill
        v.observe(w,h,masked,WgEngine.PACKAGE,2)
        val unknown=v.observe(w,h,masked,WgEngine.PACKAGE,3)
        assertFalse(2 in unknown.selectedBoosters)
        assertFalse(2 in unknown.boosterPrices)
        assertNull(WgEngine().step(unknown).action)
    }

    @Test fun realHomeButtonUsesNumberNotGarden() {
        val path=System.getenv("WG_REPLAY_DIR")
        assumeTrue("Set WG_REPLAY_DIR for private home reference", path!=null)
        val im=ImageIO.read(File(path!!,"home.jpg"))
        val w=im.width;val h=im.height;val pixels=im.getRGB(0,0,w,h,null,0,w)
        fun classify(px:IntArray):WgObservation {
            val v=WgVision()
            v.observe(w,h,px,WgEngine.PACKAGE,1)
            return v.observe(w,h,px,WgEngine.PACKAGE,2)
        }
        val home=classify(pixels)
        assertEquals(WgScene.HOME,home.scene)
        assertEquals(19002,home.level)
        assertEquals(WgControl.START,WgEngine().step(home).action?.control)
        val button=home.controlBounds.getValue(WgControl.START)
        // Synthetic garden variation removes the central art only, preserving
        // all surrounding HUD, actual level-button pixels and other UI.
        val changedGarden=pixels.copyOf()
        for(y in (h*.32).toInt() until (h*.75).toInt())
            for(x in (w*.14).toInt() until (w*.82).toInt())changedGarden[y*w+x]=0xff54705d.toInt()
        val changed=classify(changedGarden)
        assertEquals(WgScene.HOME,changed.scene)
        assertEquals(home.level,changed.level)
        assertEquals(button,changed.controlBounds[WgControl.START])
        // Removing the actual visible white number must not permit a START tap,
        // despite preserving its red/gold outline and the HUD.
        val x0=((button.left+(button.right-button.left)*.10)*w).toInt()
        val x1=((button.left+(button.right-button.left)*.83)*w).toInt()+2
        val y0=((button.top+(button.bottom-button.top)*.31)*h).toInt()
        val y1=((button.top+(button.bottom-button.top)*.66)*h).toInt()+2
        val noNumber=pixels.copyOf()
        val red=pixels[(y0-5)*w+(x0+x1)/2]
        for(y in y0 until y1)for(x in x0 until x1)noNumber[y*w+x]=red
        val decoy=classify(noNumber)
        assertFalse(WgControl.START in decoy.controls)
        assertNull(WgEngine().step(decoy).action)
        // Digit replacement using only actual captured glyph pixels. This is a
        // synthetic test of a changed level string, not a second live level.
        fun white(c:Int):Boolean {val r=c shr 16 and 255;val g=c shr 8 and 255;val b=c and 255;return r>215&&g>215&&b>190&&r-g<27}
        val runs=mutableListOf<IntRange>();var start=-1
        for(x in x0..x1){
            val hit=x<x1 && (y0 until y1).any{y->white(pixels[y*w+x])}
            if(hit && start<0)start=x
            if(!hit && start>=0){runs+=start until x;start=-1}
        }
        assertEquals(5,runs.size)
        val altered=pixels.copyOf()
        val source=runs[3];val dest=runs[4]
        val srcLo=source.first-2;val srcHi=source.last+2
        val dstLo=dest.first-2;val dstHi=dest.last+2
        for(y in y0 until y1)for(x in dstLo..dstHi){
            val from=srcLo+(x-dstLo)*(srcHi-srcLo)/(dstHi-dstLo)
            altered[y*w+x]=pixels[y*w+from]
        }
        val dynamic=classify(altered)
        assertEquals(WgScene.HOME,dynamic.scene)
        assertEquals(19000,dynamic.level)
        assertEquals(button,dynamic.controlBounds[WgControl.START])
    }

}
