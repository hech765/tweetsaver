package com.example.xmediasaver

import com.example.xmediasaver.data.Mp4FastStartRemuxer
import com.example.xmediasaver.data.SilentAudioMuxer
import com.example.xmediasaver.data.SyndicationTokenGenerator
import com.example.xmediasaver.data.TweetUrlParser
import com.example.xmediasaver.domain.OutputFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Comprehensive End-to-End Pipeline test verifying the complete dataflow:
 * 1. URL extraction and Syndication token generation
 * 2. MP4 FastStart atom relocation (moov before mdat with stco shift)
 * 3. ChannelFlow multi-coroutine non-blocking emissions (Flow invariant safety)
 * 4. MediaStore formatting and double-extension prevention
 * 5. Audio track detection logic
 */
class EndToEndPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testE2E_UrlParsingAndTokenGeneration() {
        val shareText = "Look at this video! https://x.com/Android/status/1855621487920158720?s=20 (shared from X)"
        val tweetId = TweetUrlParser.extractFirstTweetId(shareText)
        assertNotNull("Tweet ID must be extracted from share text", tweetId)
        assertEquals("1855621487920158720", tweetId)

        val token = SyndicationTokenGenerator.generateToken(tweetId!!)
        assertTrue("Syndication token must not be empty", token.isNotEmpty())
        assertFalse("Token must not contain dot", token.contains('.'))
        assertFalse("Token must not contain zero", token.contains('0'))
    }

    @Test
    fun testE2E_Mp4FastStartRemuxingWorkflow() {
        // Build synthetic non-FastStart MP4: ftyp (24 bytes) + mdat (40 bytes) + moov (64 bytes)
        val inputFile = tempFolder.newFile("e2e_source.mp4")
        val outputFile = tempFolder.newFile("e2e_faststart.mp4")

        FileOutputStream(inputFile).use { fos ->
            // 1. ftyp atom (24 bytes)
            val ftyp = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
            ftyp.putInt(24)
            ftyp.put("ftyp".toByteArray(Charsets.US_ASCII))
            ftyp.put("isom".toByteArray(Charsets.US_ASCII))
            ftyp.putInt(512)
            ftyp.put("isom".toByteArray(Charsets.US_ASCII))
            ftyp.put("iso2".toByteArray(Charsets.US_ASCII))
            fos.write(ftyp.array())

            // 2. mdat atom (40 bytes)
            val mdat = ByteBuffer.allocate(40).order(ByteOrder.BIG_ENDIAN)
            mdat.putInt(40)
            mdat.put("mdat".toByteArray(Charsets.US_ASCII))
            for (i in 0 until 32) {
                mdat.put(i.toByte())
            }
            fos.write(mdat.array())

            // 3. moov atom with trak -> mdia -> minf -> stbl -> stco (64 bytes)
            val moov = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN)
            moov.putInt(64)
            moov.put("moov".toByteArray(Charsets.US_ASCII))
            moov.putInt(56) // trak
            moov.put("trak".toByteArray(Charsets.US_ASCII))
            moov.putInt(48) // mdia
            moov.put("mdia".toByteArray(Charsets.US_ASCII))
            moov.putInt(40) // minf
            moov.put("minf".toByteArray(Charsets.US_ASCII))
            moov.putInt(32) // stbl
            moov.put("stbl".toByteArray(Charsets.US_ASCII))
            moov.putInt(24) // stco
            moov.put("stco".toByteArray(Charsets.US_ASCII))
            moov.putInt(0)  // version=0, flags=0
            moov.putInt(1)  // entry count = 1
            moov.putInt(24) // chunk offset pointing to mdat payload at offset 24 + 8 = 32
            fos.write(moov.array())
        }

        // Execute FastStart Remuxer
        val wasRemuxed = Mp4FastStartRemuxer.process(inputFile, outputFile)
        assertTrue("File with moov after mdat must be remuxed", wasRemuxed)
        assertEquals("Remuxed file size must match input size exactly", inputFile.length(), outputFile.length())

        // Verify Atom Order in Output File
        val outBytes = outputFile.readBytes()
        val bb = ByteBuffer.wrap(outBytes).order(ByteOrder.BIG_ENDIAN)

        // 1. ftyp at index 0 (24 bytes)
        assertEquals(24, bb.getInt(0))
        val ftypTag = String(outBytes.copyOfRange(4, 8), Charsets.US_ASCII)
        assertEquals("ftyp", ftypTag)

        // 2. moov immediately follows ftyp at offset 24 (64 bytes)
        val moovTag = String(outBytes.copyOfRange(28, 32), Charsets.US_ASCII)
        assertEquals("moov", moovTag)
        assertEquals(64, bb.getInt(24))

        // 3. mdat follows moov at offset 24 + 64 = 88
        val mdatTag = String(outBytes.copyOfRange(92, 96), Charsets.US_ASCII)
        assertEquals("mdat", mdatTag)
        assertEquals(40, bb.getInt(88))

        // 4. Verify stco chunk offset was shifted forward by moov size (24 + 64 = 88)
        val newChunkOffset = bb.getInt(24 + 56)
        assertEquals(88, newChunkOffset)
    }

    @Test
    fun testE2E_SilentAudioTrackDetector() {
        // Verifies detector safely returns false for missing or non-audio file
        val missingFile = File(tempFolder.root, "non_existent.mp4")
        assertFalse(SilentAudioMuxer.hasAudioTrack(missingFile))

        val dummyFile = tempFolder.newFile("dummy.txt")
        dummyFile.writeText("hello world")
        assertFalse(SilentAudioMuxer.hasAudioTrack(dummyFile))
    }

    @Test
    fun testE2E_ChannelFlowConcurrencySafety() = runBlocking {
        // Tests that channelFlow allows multi-context progress emissions without Flow invariant crashes
        val flow = channelFlow {
            send("starting")
            withContext(Dispatchers.IO) {
                for (pct in 1..5) {
                    send("progress_$pct")
                }
            }
            withContext(Dispatchers.Default) {
                send("converting")
            }
            send("done")
        }

        val emitted = flow.toList()
        assertEquals(
            listOf("starting", "progress_1", "progress_2", "progress_3", "progress_4", "progress_5", "converting", "done"),
            emitted
        )
    }

    @Test
    fun testE2E_OutputFormatMimeAndExtensionIntegrity() {
        val tweetId = "1855621487920158720"
        val timestamp = System.currentTimeMillis()

        // 1. MP4 Format
        val mp4Name = "X_VIDEO_${tweetId}_$timestamp.${OutputFormat.MP4.extension}"
        assertEquals("video/mp4", OutputFormat.MP4.mimeType)
        assertTrue(mp4Name.endsWith(".mp4"))
        assertFalse(mp4Name.contains(".gif"))

        // 2. Photo Format
        val photoName = "X_PHOTO_${tweetId}_$timestamp.${OutputFormat.PHOTO.extension}"
        assertEquals("image/jpeg", OutputFormat.PHOTO.mimeType)
        assertTrue(photoName.endsWith(".jpg"))
    }
}
