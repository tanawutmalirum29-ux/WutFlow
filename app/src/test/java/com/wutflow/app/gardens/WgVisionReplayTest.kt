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
            if(name=="board.jpg"){assertEquals(21,next.moves);assertEquals(2,next.darts);assertTrue(next.board.size>=10);assertEquals(mapOf("rainbow" to 16,"ice" to 36,"bow" to 20),next.targets)}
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

    @Test fun actualGoalCountersAndArmedBoardRelocalization() {
        val path=System.getenv("WG_REPLAY_DIR")
        assumeTrue("Set WG_REPLAY_DIR for private board references", path!=null)
        val v=WgVision();var id=0L
        fun observe(name:String):WgObservation {
            val im=ImageIO.read(File(path!!,name))
            val px=im.getRGB(0,0,im.width,im.height,null,0,im.width)
            assertFalse(v.observe(im.width,im.height,px,WgEngine.PACKAGE,++id).stable)
            return v.observe(im.width,im.height,px,WgEngine.PACKAGE,++id)
        }
        val a=observe("board-goals-26.jpg")
        val b=observe("board-goals-25.jpg")
        val c=observe("board-goals-24.jpg")
        assertEquals(mapOf("box" to 10,"owl" to 60,"bone" to 10,"fish" to 12),a.targets)
        assertEquals(mapOf("box" to 10,"owl" to 54,"bone" to 0,"fish" to 12),b.targets)
        assertEquals(mapOf("box" to 10,"owl" to 47,"bone" to 0,"fish" to 12),c.targets)
        assertEquals(listOf(26,25,24),listOf(a.moves,b.moves,c.moves))
        assertEquals(listOf(0,0,3),listOf(a.darts,b.darts,c.darts))
        for(o in listOf(a,b,c)){
            assertTrue(o.stable);assertEquals(WgScene.BOARD,o.scene)
            assertTrue(o.board.size>=50)
            assertEquals(o.board.size,o.board.map{it.row to it.col}.distinct().size)
            assertTrue(o.board.all{it.bounds?.contains(it.point)==true})
            assertTrue(o.board.any{it.label=="owl_house" && "owl" in it.targetIds})
            assertTrue(o.board.any{it.label=="purple_crate" && "box" in it.targetIds})
            assertTrue(o.board.any{it.label.startsWith("fish_") && "fish" in it.targetIds})
            assertFalse(o.board.any{"bone" in it.targetIds}) // no unconfirmed association
        }
        assertEquals(mapOf("fish_locked" to 6),a.board.filter{"fish" in it.targetIds}.groupingBy{it.label}.eachCount())
        assertEquals(mapOf("fish_locked" to 2,"fish_closed" to 2,"fish_open" to 2),b.board.filter{"fish" in it.targetIds}.groupingBy{it.label}.eachCount())
        assertEquals(mapOf("fish_closed" to 2,"fish_open" to 2,"fish_loose" to 4),c.board.filter{"fish" in it.targetIds}.groupingBy{it.label}.eachCount())
        val ordinals=mapOf("fish_locked" to 3,"fish_closed" to 2,"fish_open" to 1,"fish_loose" to 0)
        assertTrue(listOf(a,b,c).flatMap{it.board}.filter{"fish" in it.targetIds}.all{it.obstacleLayers==ordinals[it.label]})
        val armed=observe("armed-goals.jpg")
        assertEquals(WgScene.BOARD,armed.scene)
        assertTrue(armed.stable);assertTrue(armed.dartArmed)
        assertEquals(c.targets,armed.targets);assertEquals(c.darts,armed.darts)
        assertEquals(c.board.map{Triple(it.row,it.col,it.label)},armed.board.map{Triple(it.row,it.col,it.label)})
        assertTrue(armed.board.all{it.bounds?.contains(it.point)==true})
        v.reset()
        val withoutPrior=observe("armed-goals.jpg")
        assertTrue(withoutPrior.dartArmed)
        assertTrue(withoutPrior.targets.isEmpty())
        assertTrue(withoutPrior.board.isEmpty())
        assertNull(withoutPrior.darts)
        v.reset()
        observe("board-goals-25.jpg")
        val mismatched=observe("armed-goals.jpg")
        assertTrue(mismatched.dartArmed)
        assertTrue(mismatched.targets.isEmpty())
        assertTrue(mismatched.board.isEmpty())
    }

    @Test fun unknownGoalArtOrMaskedTickNeverMeansZero() {
        val path=System.getenv("WG_REPLAY_DIR")
        assumeTrue("Set WG_REPLAY_DIR for private board references", path!=null)
        val im=ImageIO.read(File(path!!,"board-goals-25.jpg"))
        val w=im.width;val h=im.height;val px=im.getRGB(0,0,w,h,null,0,w)
        fun classify(a:IntArray):WgObservation {
            val v=WgVision()
            v.observe(w,h,a,WgEngine.PACKAGE,1)
            return v.observe(w,h,a,WgEngine.PACKAGE,2)
        }
        val base=classify(px)
        assertEquals(0,base.targets["bone"])
        // Synthetic occlusion of the completion check only. No zero can be inferred.
        val noTick=px.copyOf()
        fun fill(a:IntArray,x0:Int,y0:Int,x1:Int,y1:Int,c:Int){
            for(y in y0*h/333 until y1*h/333)for(x in x0*w/480 until x1*w/480)a[y*w+x]=c
        }
        fill(noTick,44,195,57,205,0xffffd8d1.toInt())
        val unreadable=classify(noTick)
        assertFalse(unreadable.targets.containsKey("bone"))
        assertTrue(unreadable.targets.isEmpty())
        // Distinct unsupported saturated art in one real goal-icon region.
        val unknown=px.copyOf()
        fill(unknown,35,155,54,168,0xff812be8.toInt())
        val unrecognized=classify(unknown)
        assertTrue(unrecognized.targets.isEmpty())
        // Remove the green plus glyph while leaving the dart panel visible.
        val noPlus=px.copyOf()
        fill(noPlus,421,163,434,175,0xffb9e891.toInt())
        assertNull(classify(noPlus).darts)
    }

    @Test fun suppliedIsolatedFishStageArtwork() {
        val path=System.getenv("WG_REPLAY_DIR")
        assumeTrue("Set WG_REPLAY_DIR for private object references", path!=null)
        val v=WgVision()
        for(label in listOf("locked","closed","open","loose")){
            val im=ImageIO.read(File(path!!,"fish-"+label+".jpg"))
            val px=im.getRGB(0,0,im.width,im.height,null,0,im.width)
            val f=WgFrame(im.width,im.height,px,WgEngine.PACKAGE,1)
            assertEquals("fish_"+label,v.classifyFishCrop(f))
            assertNull(v.classifyFishCrop(f.copy(argb=IntArray(px.size){0xff5566aa.toInt()})))
        }
    }

}
