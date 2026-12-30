package com.wutflow.app.gardens

import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The owner recording is private. Replays never send Android touch events. */
class WgHomeWarmReplayTest {
    @Test fun warmColorsAloneDoNotIdentifyHome() {
        val w=480;val h=270;val pixels=IntArray(w*h){0xff54715d.toInt()}
        // Deliberately button-like, but no readable level or independent HUD evidence.
        val shape=listOf("01110000","00111100","01111110","10000111","10000011","11111110","11111100","11110000")
        for(y in 0 until 8)for(x in 0 until 8)if(shape[y][x]=='1')
            for(dy in 0 until 5)for(dx in 0 until 5)pixels[(220+y*5+dy)*w+430+x*5+dx]=if(dx==0)0xffc94416.toInt() else 0xffefa221.toInt()
        val detector=WgVision()
        detector.observe(w,h,pixels,WgEngine.PACKAGE,1)
        val result=detector.observe(w,h,pixels,WgEngine.PACKAGE,2)
        assertFalse(WgControl.START in result.controls)
        assertFalse(result.stable&&result.scene==WgScene.HOME)
    }

    @Test fun liveHomePaletteAndNegativeControls() {
        val path=System.getenv("WG_HOME_REPLAY_DIR")
        assumeTrue("Set WG_HOME_REPLAY_DIR to authorized clip-derived frames", path!=null)
        val frames=File(path!!).listFiles{f->f.extension=="png"}!!.sortedBy{it.name}
        assertTrue(frames.size>=3)
        val vision=WgVision()
        val observations=frames.mapIndexed { i, file->
            val im=ImageIO.read(file);val px=im.getRGB(0,0,im.width,im.height,null,0,im.width)
            vision.observe(im.width,im.height,px,WgEngine.PACKAGE,(i+1).toLong())
        }
        val expected=System.getenv("WG_HOME_EXPECTED_LEVEL")?.toIntOrNull() ?: error("WG_HOME_EXPECTED_LEVEL must be read from the private frame")
        val homes=observations.filter{it.scene==WgScene.HOME}
        assertTrue("At least two distinct consecutive frames must corroborate home", observations.take(3).any{it.stable&&it.scene==WgScene.HOME})
        assertTrue(homes.size>=3)
        assertTrue(homes.all{it.level==expected && it.controlBounds[WgControl.START]?.valid()==true})
        val im=ImageIO.read(frames.first());val w=im.width;val h=im.height
        val original=im.getRGB(0,0,w,h,null,0,w)
        val bounds=observations.first().controlBounds.getValue(WgControl.START)
        fun rejected(px:IntArray){val detector=WgVision();detector.observe(w,h,px,WgEngine.PACKAGE,1);val result=detector.observe(w,h,px,WgEngine.PACKAGE,2);assertFalse(WgControl.START in result.controls)}
        val noNumber=original.copyOf()
        for(y in ((bounds.top+(bounds.bottom-bounds.top)*.25)*h).toInt() until ((bounds.top+(bounds.bottom-bounds.top)*.75)*h).toInt())
            for(x in ((bounds.left+(bounds.right-bounds.left)*.08)*w).toInt() until ((bounds.left+(bounds.right-bounds.left)*.87)*w).toInt())noNumber[y*w+x]=0xffe89127.toInt()
        rejected(noNumber)
        val noHud=original.copyOf()
        for(y in 0 until (h*.19).toInt())for(x in (w*.48).toInt() until w)noHud[y*w+x]=0xff386e53.toInt()
        rejected(noHud)
        rejected(IntArray(w*h){0xffffa020.toInt()})
    }
}
