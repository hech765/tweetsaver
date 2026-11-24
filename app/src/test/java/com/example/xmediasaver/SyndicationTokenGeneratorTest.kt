package com.example.xmediasaver

import com.example.xmediasaver.data.MediaExtractorRepository
import com.example.xmediasaver.data.SyndicationTokenGenerator
import com.example.xmediasaver.data.TweetUrlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyndicationTokenGeneratorTest {

    @Test
    fun testTokenDoesNotContainZeroOrDot() {
        val testIds = listOf(
            "1234567890",
            "1789456123456789012",
            "1855621487920158720",
            "20",
            "999999999999999999"
        )
        for (id in testIds) {
            val token = SyndicationTokenGenerator.generateToken(id)
            assertNotNull(token)
            assertTrue("Token should not be empty", token.isNotEmpty())
            assertFalse("Token must not contain '0'", token.contains('0'))
            assertFalse("Token must not contain '.'", token.contains('.'))
        }
    }

    @Test
    fun testTweetUrlParserSingleAndMessyText() {
        val messyShare = "Check this out! https://x.com/Android/status/1789456123456789012?s=20 it's awesome"
        val tweetId = TweetUrlParser.extractFirstTweetId(messyShare)
        assertEquals("1789456123456789012", tweetId)

        val twitterShare = "https://twitter.com/OpenAI/status/1234567890"
        val twitterId = TweetUrlParser.extractFirstTweetId(twitterShare)
        assertEquals("1234567890", twitterId)

        val webShare = "https://x.com/i/web/status/9876543210"
        val webId = TweetUrlParser.extractFirstTweetId(webShare)
        assertEquals("9876543210", webId)
    }

    @Test
    fun testTweetUrlParserBatchInput() {
        val batchInput = """
            https://x.com/user1/status/1111111111
            Here is another https://twitter.com/user2/status/2222222222?t=xyz
            https://mobile.x.com/user3/status/3333333333
        """.trimIndent()

        val ids = TweetUrlParser.extractAllTweetIds(batchInput)
        assertEquals(listOf("1111111111", "2222222222", "3333333333"), ids)
    }

    @Test
    fun testHostAllowList() {
        assertTrue(MediaExtractorRepository.isHostAllowed("https://video.twimg.com/ext_tw_video/123/pu/vid/1280x720/xyz.mp4"))
        assertTrue(MediaExtractorRepository.isHostAllowed("https://pbs.twimg.com/media/xyz?format=jpg&name=orig"))
        assertTrue(MediaExtractorRepository.isHostAllowed("https://sub.video.twimg.com/test.mp4"))
        assertTrue(MediaExtractorRepository.isHostAllowed("https://d.fxtwitter.com/video/123.mp4"))

        assertFalse(MediaExtractorRepository.isHostAllowed("https://evil-twimg.com/malicious.mp4"))
        assertFalse(MediaExtractorRepository.isHostAllowed("https://not-twimg.com"))
        assertFalse(MediaExtractorRepository.isHostAllowed("https://google.com/test.mp4"))
    }

    @Test
    fun testParseResolution() {
        val (res1, dims1) = MediaExtractorRepository.parseResolution("https://video.twimg.com/amplify_video/1/vid/avc1/1920x1080/sample.mp4")
        assertEquals("1080p", res1)
        assertEquals(1920, dims1.first)
        assertEquals(1080, dims1.second)

        val (res2, _) = MediaExtractorRepository.parseResolution("https://video.twimg.com/ext_tw_video/1/pu/vid/720x1280/portrait.mp4")
        assertEquals("720p", res2)

        val (res3, _) = MediaExtractorRepository.parseResolution("https://video.twimg.com/ext_tw_video/1/pu/vid/3840x2160/4k.mp4")
        assertEquals("4K", res3)
    }
}
