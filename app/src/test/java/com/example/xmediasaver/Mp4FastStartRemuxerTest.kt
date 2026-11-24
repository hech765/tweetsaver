package com.example.xmediasaver

import com.example.xmediasaver.data.Mp4FastStartRemuxer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Mp4FastStartRemuxerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createSyntheticMp4(isFastStart: Boolean): Pair<File, ByteArray> {
        val file = tempFolder.newFile()

        // ftyp: 24 bytes
        val ftyp = ByteArray(24).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(24)
            bb.put("ftyp".toByteArray(Charsets.US_ASCII))
            bb.put("isom".toByteArray(Charsets.US_ASCII))
            bb.putInt(512)
            bb.put("isom".toByteArray(Charsets.US_ASCII))
            bb.put("iso2".toByteArray(Charsets.US_ASCII))
        }

        // mdat: 40 bytes
        val mdat = ByteArray(40).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(40)
            bb.put("mdat".toByteArray(Charsets.US_ASCII))
            for (i in 0 until 32) {
                bb.put((i and 0xFF).toByte())
            }
        }

        // moov: build hierarchical atom containing stbl with stco
        // stco: 4 size, 4 tag, 1 ver, 3 flags, 4 count, 4 offset1, 4 offset2 = 24 bytes
        val stco = ByteArray(24).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(24)
            bb.put("stco".toByteArray(Charsets.US_ASCII))
            bb.put(0) // version
            bb.put(0); bb.put(0); bb.put(0) // flags
            bb.putInt(2) // entry count = 2
            val baseOffset = if (isFastStart) 24 + 48 else 24 // offset where mdat starts
            bb.putInt(baseOffset)
            bb.putInt(baseOffset + 16)
        }

        // stbl containing stco: 8 header + 24 = 32 bytes
        val stbl = ByteArray(32).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(32)
            bb.put("stbl".toByteArray(Charsets.US_ASCII))
            bb.put(stco)
        }

        // minf containing stbl: 8 header + 32 = 40 bytes
        val minf = ByteArray(40).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(40)
            bb.put("minf".toByteArray(Charsets.US_ASCII))
            bb.put(stbl)
        }

        // mdia containing minf: 8 header + 40 = 48 bytes
        val mdia = ByteArray(48).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(48)
            bb.put("mdia".toByteArray(Charsets.US_ASCII))
            bb.put(minf)
        }

        // trak containing mdia: 8 header + 48 = 56 bytes
        val trak = ByteArray(56).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(56)
            bb.put("trak".toByteArray(Charsets.US_ASCII))
            bb.put(mdia)
        }

        // moov containing trak: 8 header + 56 = 64 bytes
        val moov = ByteArray(64).apply {
            val bb = ByteBuffer.wrap(this).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(64)
            bb.put("moov".toByteArray(Charsets.US_ASCII))
            bb.put(trak)
        }

        FileOutputStream(file).use { fos ->
            if (isFastStart) {
                // ftyp (24) + moov (64) + mdat (40)
                fos.write(ftyp)
                fos.write(moov)
                fos.write(mdat)
            } else {
                // ftyp (24) + mdat (40) + moov (64)
                fos.write(ftyp)
                fos.write(mdat)
                fos.write(moov)
            }
        }

        val allBytes = file.readBytes()
        return Pair(file, allBytes)
    }

    @Test
    fun `already faststart mp4 returns false without alteration`() {
        val (inputFile, _) = createSyntheticMp4(isFastStart = true)
        val outputFile = tempFolder.newFile()

        val changed = Mp4FastStartRemuxer.process(inputFile, outputFile)
        assertFalse(changed)
        assertEquals(inputFile.length(), outputFile.length())
    }

    @Test
    fun `non-faststart mp4 moves moov before mdat and shifts chunk offsets correctly`() {
        val (inputFile, _) = createSyntheticMp4(isFastStart = false)
        val outputFile = tempFolder.newFile()

        val changed = Mp4FastStartRemuxer.process(inputFile, outputFile)
        assertTrue(changed)
        assertEquals(inputFile.length(), outputFile.length())

        // Read output file atoms
        val bytes = outputFile.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)

        // 1. ftyp at 0 (size 24)
        assertEquals(24, bb.getInt(0))
        val ftypTag = String(bytes, 4, 4, Charsets.US_ASCII)
        assertEquals("ftyp", ftypTag)

        // 2. moov must now be at 24 (size 64)
        assertEquals(64, bb.getInt(24))
        val moovTag = String(bytes, 28, 4, Charsets.US_ASCII)
        assertEquals("moov", moovTag)

        // 3. mdat must now be at 24 + 64 = 88 (size 40)
        assertEquals(40, bb.getInt(88))
        val mdatTag = String(bytes, 92, 4, Charsets.US_ASCII)
        assertEquals("mdat", mdatTag)

        // 4. Verify that stco chunk offsets were adjusted by +64 (moov size)
        // Original non-faststart offset1 was 24, now should be 24 + 64 = 88 (start of mdat)
        // Original offset2 was 24 + 16 = 40, now should be 40 + 64 = 104
        // Position of stco in output:
        // moov starts at 24.
        // moov header: 8 bytes -> trak at 32.
        // trak header: 8 bytes -> mdia at 40.
        // mdia header: 8 bytes -> minf at 48.
        // minf header: 8 bytes -> stbl at 56.
        // stbl header: 8 bytes -> stco at 64.
        // stco header: 8 bytes (size + tag) + 4 bytes (ver/flags) + 4 bytes (count) -> entries start at 64 + 16 = 80.
        val offset1 = bb.getInt(80)
        val offset2 = bb.getInt(84)
        assertEquals(88, offset1)
        assertEquals(104, offset2)
    }
}
