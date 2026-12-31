package com.wutflow.app.pool.research

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BinaryInspectionTest {
    @get:Rule val tmp=TemporaryFolder()
    private fun inspect(data:ByteArray)=BinaryInspection.inspect(data.inputStream())

    @Test fun opaqueBytesAreNotDiagnosedAsEncryption() {
        val scan=inspect(ByteArray(256) { it.toByte() })
        assertEquals(8.0,scan.getDouble("entropy_bits_per_byte"),1e-9)
        assertEquals("UNRECOGNIZED",scan.getJSONObject("format").getString("type"))
        assertFalse(scan.toString().contains("encrypted",true))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            inspect("abc".toByteArray()).getString("sha256"))
        assertTrue(inspect(byteArrayOf()).isNull("entropy_bits_per_byte"))
    }
    @Test fun elfChecksTableBoundsAndArchitecture() {
        val bytes=ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(byteArrayOf(127,69,76,70,2,1,1))
            putShort(16,3); putShort(18,183); putInt(20,1); putLong(32,64)
            putShort(52,64); putShort(54,56); putShort(56,1)
        }.array()
        assertTrue(inspect(bytes).getJSONObject("format").getBoolean("arm64_shared_header"))
        for (n in 4..119) assertEquals("INVALID_OR_TRUNCATED_HEADER",
            inspect(bytes.copyOf(n)).getJSONObject("format").getString("elf"))
        bytes[18]=62
        assertFalse(inspect(bytes).getJSONObject("format").getBoolean("arm64_shared_header"))
    }
    @Test fun zipCrcAndVersionDiffAreIndependentFromElfRecognition() {
        fun make(value:Int):File {
            val file=tmp.newFile()
            ZipOutputStream(file.outputStream()).use { z ->
                for (name in listOf("classes.dex","lib/arm64-v8a/libgame-BPM-GooglePlay-Gold-Release-Module-4100.so")) {
                    z.putNextEntry(ZipEntry(name))
                    z.write(value)
                    z.closeEntry()
                }
            }
            return file
        }
        val file=make(5)
        val a=BinaryInspection.archive(file,"base.apk")
        assertEquals(2,a.getInt("entries_checked"))
        assertEquals("SIZE_CRC_OK",a.getString("integrity"))
        assertFalse(a.getJSONArray("libraries").getJSONObject(0).getBoolean("matches_reported_size_only"))
        val b=BinaryInspection.archive(make(6),"base.apk")
        val diff=BinaryInspection.compare(JSONArray().put(a),JSONArray().put(b))
        assertEquals(1,diff.getJSONArray("layout_or_library_changed").length())
        val bytes=file.readBytes()
        val offset=bytes.indices.first { bytes[it]==80.toByte() && bytes[it+1]==75.toByte() && bytes[it+2]==1.toByte() }
        bytes[offset+16]=(bytes[offset+16].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertNotEquals("SIZE_CRC_OK",BinaryInspection.archive(file,"base.apk").getString("integrity"))
        file.writeText("unreadable")
        assertEquals("INCOMPLETE",BinaryInspection.archive(file,"base.apk").getString("integrity"))
    }
}
