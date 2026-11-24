package com.example.xmediasaver

import com.example.xmediasaver.domain.OutputFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputFormatTest {

    @Test
    fun testOutputFormatExtensionsAndMimeTypes() {
        // Assert Video MP4 properties
        assertEquals("mp4", OutputFormat.MP4.extension)
        assertEquals("video/mp4", OutputFormat.MP4.mimeType)

        // Assert Photo properties
        assertEquals("jpg", OutputFormat.PHOTO.extension)
        assertEquals("image/jpeg", OutputFormat.PHOTO.mimeType)
    }

    @Test
    fun testGeneratedFilenamesHaveNoDoubleExtensions() {
        val tweetId = "2120466465916936539"
        val timestamp = 1731345678000L

        val videoFilename = "X_VIDEO_${tweetId}_$timestamp.${OutputFormat.MP4.extension}"
        val photoFilename = "X_PHOTO_${tweetId}_$timestamp.${OutputFormat.PHOTO.extension}"

        assertTrue(videoFilename.endsWith(".mp4"))
        assertFalse(videoFilename.contains(".gif.mp4"))
        assertFalse(videoFilename.contains(".mp4.mp4"))

        assertTrue(photoFilename.endsWith(".jpg"))
        assertFalse(photoFilename.contains(".jpg.mp4"))
    }

    @Test
    fun testH264PreferenceOverAV1AndVP9() {
        val h264Url = "https://video.twimg.com/amplify_video/123/vid/avc1/720x1280/file.mp4"
        val standardUrl = "https://video.twimg.com/amplify_video/123/vid/720x1280/file.mp4"
        val av1Url = "https://video.twimg.com/amplify_video/123/vid/av01/1080x1920/file.mp4"
        val vp9Url = "https://video.twimg.com/amplify_video/123/vid/vp9/720x1280/file.mp4"

        assertTrue(com.example.xmediasaver.data.MediaExtractorRepository.isH264Preferred(h264Url))
        assertTrue(com.example.xmediasaver.data.MediaExtractorRepository.isH264Preferred(standardUrl))
        assertFalse(com.example.xmediasaver.data.MediaExtractorRepository.isH264Preferred(av1Url))
        assertFalse(com.example.xmediasaver.data.MediaExtractorRepository.isH264Preferred(vp9Url))

        val variants = listOf(
            com.example.xmediasaver.domain.MediaVariant(url = av1Url, bitrate = 2_000_000L, resolution = "1080p"),
            com.example.xmediasaver.domain.MediaVariant(url = standardUrl, bitrate = 1_000_000L, resolution = "720p"),
            com.example.xmediasaver.domain.MediaVariant(url = h264Url, bitrate = 1_500_000L, resolution = "720p")
        )

        val sorted = variants.sortedWith(
            compareByDescending<com.example.xmediasaver.domain.MediaVariant> {
                com.example.xmediasaver.data.MediaExtractorRepository.isH264Preferred(it.url)
            }.thenByDescending { it.bitrate }
        )

        // The highest bitrate H.264 variant must be chosen first, despite AV1 having higher bitrate
        assertEquals(h264Url, sorted.first().url)
        assertEquals(standardUrl, sorted[1].url)
        assertEquals(av1Url, sorted[2].url)

        // MediaItem.bestVariant must also choose H.264 over higher-bitrate AV1
        val item = com.example.xmediasaver.domain.MediaItem(
            id = "test_video",
            type = com.example.xmediasaver.domain.MediaType.VIDEO,
            previewUrl = "",
            variants = variants
        )
        assertEquals(h264Url, item.bestVariant?.url)
    }
}
