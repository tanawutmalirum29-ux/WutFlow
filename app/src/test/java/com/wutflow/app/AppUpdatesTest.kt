package com.wutflow.app

import org.junit.Assert.*
import org.junit.Test
import java.net.URL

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
}
