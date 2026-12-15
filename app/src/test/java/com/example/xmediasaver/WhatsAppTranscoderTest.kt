package com.example.xmediasaver

import android.media.MediaFormat
import com.example.xmediasaver.data.WhatsAppTranscoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppTranscoderTest {

    @Test
    fun `alignDimensions snaps non-mod-16 Twitter GIF dims and clamps bounds`() {
        // User's failing GIF dimensions (374x228) -> nearest multiples of 16 (368x224)
        assertEquals(Pair(368, 224), WhatsAppTranscoder.alignDimensions(374, 228))
        assertEquals(Pair(240, 240), WhatsAppTranscoder.alignDimensions(240, 240))
        assertEquals(Pair(1280, 720), WhatsAppTranscoder.alignDimensions(1920, 1080))
        assertEquals(Pair(720, 1280), WhatsAppTranscoder.alignDimensions(1080, 1920))
        assertEquals(Pair(480, 480), WhatsAppTranscoder.alignDimensions(0, 0))
        assertEquals(Pair(64, 64), WhatsAppTranscoder.alignDimensions(32, 32))
    }

    @Test
    fun `needsTranscode enforces re-encode for GIFs, silent streams, non-AVC, and non-mod-16`() {
        val compliantVideo = WhatsAppTranscoder.VideoProbe(
            hasVideo = true,
            hasAudio = true,
            videoMime = MediaFormat.MIMETYPE_VIDEO_AVC,
            width = 1280,
            height = 720,
            rotation = 0
        )
        assertFalse(WhatsAppTranscoder.needsTranscode(compliantVideo, isGif = false))

        // Always transcode Twitter GIFs (B-frames / Main profile / iso5 brand)
        assertTrue(WhatsAppTranscoder.needsTranscode(compliantVideo, isGif = true))

        // Silent video
        assertTrue(WhatsAppTranscoder.needsTranscode(compliantVideo.copy(hasAudio = false), isGif = false))

        // AV1 or non-H.264 stream
        assertTrue(WhatsAppTranscoder.needsTranscode(compliantVideo.copy(videoMime = "video/av01"), isGif = false))

        // Non-mod-16 dimensions (e.g. 374x228)
        assertTrue(WhatsAppTranscoder.needsTranscode(compliantVideo.copy(width = 374, height = 228), isGif = false))
    }
}
