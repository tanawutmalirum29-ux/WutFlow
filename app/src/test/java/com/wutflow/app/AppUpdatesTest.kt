package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files

class AppUpdatesTest {
    @Test fun strictVersionCheckNeverDowngradesOrCrossInstalls(){
        val release=AppUpdates.parse("""{"package":"com.wutflow.app","versionCode":23,"versionName":"0.7.1"}""")
        assertEquals("WutFlow-0.7.1.apk",release.fileName)
        assertTrue(AppUpdates.newer(release,22,"0.7.0"))
        assertFalse(AppUpdates.newer(release,23,"0.7.0"))
        assertFalse(AppUpdates.newer(release,22,"0.7.2"))
        for(bad in listOf(
            """{"package":"com.example.other","versionCode":23,"versionName":"0.7.1"}""",
            """{"package":"com.wutflow.app","versionCode":23.5,"versionName":"0.7.1"}""",
            """{"package":"com.wutflow.app","versionCode":23,"versionName":"../other"}""",
            """{"package":"com.wutflow.app","versionCode":23,"versionName":"0.7.1","url":"https://other.example/evil.apk"}"""
        ))assertTrue(runCatching{AppUpdates.parse(bad)}.isFailure)
    }
    @Test fun checksumBoundToExactOfficialFile(){
        val release=AppUpdate("0.7.1",23)
        val hash="a".repeat(64)
        assertEquals(hash,AppUpdates.checksum("$hash  WutFlow-0.7.1.apk\n",release))
        assertTrue(runCatching{AppUpdates.checksum("$hash  WutFlow-0.7.0.apk",release)}.isFailure)
        assertTrue(runCatching{AppUpdates.checksum("$hash  ../WutFlow-0.7.1.apk",release)}.isFailure)
    }
    @Test fun redirectPolicyRejectsOtherHostsAndPlaintext(){
        assertTrue(AppUpdates.allowed(URL("https://github.com/tanawutmalirum29-ux/WutFlow/releases/latest/download/version.json")))
        assertTrue(AppUpdates.allowed(URL("https://release-assets.githubusercontent.com/assets/file")))
        assertFalse(AppUpdates.allowed(URL("http://github.com/file")))
        assertFalse(AppUpdates.allowed(URL("https://github.com.evil.example/file")))
        assertFalse(AppUpdates.allowed(URL("https://github.com:444/file")))
    }

    @Test fun reusingAnAndroidCacheAliasDoesNotDeleteTheVerifiedDownload() {
        val temp = Files.createTempDirectory("wutflow-updates").toFile()
        val alias = File(temp,"alias")
        try {
            val cache = File(temp,"real").apply { mkdirs() }
            Files.createSymbolicLink(alias.toPath(),cache.toPath())
            val old = AppUpdates.verifiedFile(cache,"a".repeat(64))
            old.parentFile!!.mkdirs()
            old.writeText("older")
            val part = File(alias,"transfer").apply { writeText("verified") }
            val keep = AppUpdates.retainVerified(alias,part,"b".repeat(64))
            assertEquals("verified",keep.readText())
            assertEquals(keep,AppUpdates.verifiedFile(cache,"b".repeat(64)))
            assertFalse(old.exists())
            assertFalse(part.exists())
            assertTrue(runCatching { AppUpdates.verifiedFile(cache,"../outside") }.isFailure)
        } finally {
            alias.delete()
            temp.deleteRecursively()
        }
    }

    @Test fun interruptedTransfersResumeFromExactlyTheSavedByteCount() {
        val part = File.createTempFile("wutflow","part")
        try {
            val first = AppUpdates.transfer(200,0,8,null)
            val error = runCatching { AppUpdates.copyTransfer(part,first,"abc".byteInputStream()) {} }
            assertTrue(error.exceptionOrNull() is IOException)
            assertEquals(3L,part.length())
            val rest = AppUpdates.transfer(206,part.length(),5,"bytes 3-7/8")
            var progress: Int? = null
            AppUpdates.copyTransfer(part,rest,"defgh".byteInputStream()) { progress = it }
            assertEquals("abcdefgh",part.readText())
            assertEquals(100,progress)
            // A server ignoring the Range header must never duplicate existing bytes.
            val retry = AppUpdates.transfer(200,part.length(),4,null)
            AppUpdates.copyTransfer(part,retry,"new!".byteInputStream()) {}
            assertEquals("new!",part.readText())
        } finally { part.delete() }
    }

    @Test fun invalidPartialResponsesNeverAppendToTheDownload() {
        for (range in listOf(null,"bytes 0-7/8","bytes 4-7/8","bytes 3-6/8","bytes 3-7/10","bytes 3-7/*")) {
            assertTrue(runCatching { AppUpdates.transfer(206,3,5,range) }.isFailure)
        }
        assertTrue(runCatching { AppUpdates.transfer(206,3,9,"bytes 3-7/8") }.isFailure)
        assertTrue(runCatching { AppUpdates.transfer(206,0,8,"bytes 0-7/8") }.isFailure)
        assertTrue(runCatching { AppUpdates.transfer(200,0,Long.MAX_VALUE,null) }.isFailure)
        assertTrue(runCatching { AppUpdates.transfer(403,0,10,null) }.isFailure)
    }
}
