package com.wutflow.app

import org.junit.Assert.assertEquals
import org.junit.Test

class GameLaunchTest {
    @Test fun launcherUsesEachSelectedGamePackage() {
        assertEquals("com.supercell.hayday", Game.HAYDAY.packageName)
        assertEquals("com.miniclip.eightballpool", Game.POOL.packageName)
        assertEquals("8 Ball Pool", Game.POOL.launchTitle)
        assertEquals("com.block.juggle",Game.BLOCK.packageName) // Owner-confirmed Block Blast package.
    }
}
