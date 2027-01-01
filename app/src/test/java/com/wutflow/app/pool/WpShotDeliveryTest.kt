package com.wutflow.app.pool

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** No credentials or remote requests. The transport returns controlled receipts. */
class WpShotDeliveryTest {
    @get:Rule val folder=TemporaryFolder()
    private fun pair(multipart:Boolean=false):File {
        val id=UUID.randomUUID().toString()
        val movie=File(folder.root,"$id.mp4").also{it.writeText("ab")}
        val json=JSONObject().put("game_id","pool").put("shot_id",id)
            .put("video_bytes",movie.length()).put("video_sha256",WpShotInbox.sha(movie))
            .put("session_id",UUID.randomUUID().toString()).put("sequence",0)
        if(multipart)json.put("video_parts",JSONArray(listOf("a","b").mapIndexed{i,v->
            JSONObject().put("index",i).put("offset",i).put("bytes",1).put("sha256",v.studyHash())
        }))
        return File(folder.root,"$id.json").also{it.writeText(json.toString())}
    }
    private fun receipt(hash:String)=JSONObject().put("stored",true).put("sha256",hash)

    @Test fun missingVideoDoesNotBlockLaterGoodPairs() {
        val bad=pair()
        assertTrue(File(folder.root,bad.nameWithoutExtension+".mp4").delete())
        bad.setLastModified(1000L)
        val ok=pair()
        var count=0
        assertNotNull(WpShotInbox.deliver(folder.root,{false},{receipt(it.digest)}){count++})
        assertEquals(1,count)
        assertTrue(bad.exists())
        assertFalse(ok.exists())
    }
    @Test fun lostJsonReceiptKeepsBothFilesAndRetriesIdenticalPaths() {
        val file=pair()
        val sent=mutableListOf<String>()
        fun deliver(fail:Boolean)=WpShotInbox.deliver(folder.root,{false},{
            sent+=it.path
            if(it.type=="application/json")assertEquals("ab".studyHash(),it.whole)
            receipt(if(fail && it.type=="application/json")"wrong" else it.digest)
        }){}
        assertNotNull(deliver(true))
        assertTrue(file.exists())
        assertEquals(2,folder.root.listFiles()!!.size)
        assertNull(deliver(false))
        assertEquals(sent.take(2),sent.drop(2))
        assertEquals(0,folder.root.listFiles()!!.size)
    }
    @Test fun stopBetweenPartsRetainsPairAndOrderedManifest() {
        val file=pair(true)
        val sent=mutableListOf<WpShotInbox.Upload>()
        fun deliver(stop:Boolean)=WpShotInbox.deliver(folder.root,{stop && sent.size==1},{
            sent+=it
            receipt(it.digest)
        }){}
        assertNotNull(deliver(true))
        assertTrue(file.exists())
        assertEquals(1,sent.size)
        assertNull(deliver(false))
        assertEquals(listOf(0L,0L,1L),sent.dropLast(1).map{it.offset})
        assertEquals(("1:"+"a".studyHash()+"\n1:"+"b".studyHash()).studyHash(),sent.last().manifest)
        assertEquals(0,folder.root.listFiles()!!.size)
    }
}
