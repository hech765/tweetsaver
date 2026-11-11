package com.example.xmediasaver.data

object TweetUrlParser {
    private val TWEET_URL_REGEX = Regex(
        """https?://(?:www\.|mobile\.)?(?:twitter|x)\.com/(?:[^/\s]+/status|i/status|i/web/status)/(\d+)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Extracts the first Tweet ID found in the given input text.
     */
    fun extractFirstTweetId(text: String): String? {
        val match = TWEET_URL_REGEX.find(text)
        return match?.groupValues?.getOrNull(1)
    }

    /**
     * Extracts all unique Tweet IDs from input text (supports messy shares or batch multi-line lists).
     */
    fun extractAllTweetIds(text: String): List<String> {
        return TWEET_URL_REGEX.findAll(text)
            .map { it.groupValues[1] }
            .distinct()
            .toList()
    }

    /**
     * Extracts all full Tweet URLs matching the pattern.
     */
    fun extractAllTweetUrls(text: String): List<String> {
        return TWEET_URL_REGEX.findAll(text)
            .map { it.value }
            .distinct()
            .toList()
    }
}
