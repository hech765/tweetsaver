package com.example.xmediasaver.data

import com.example.xmediasaver.domain.MediaItem
import com.example.xmediasaver.domain.MediaType
import com.example.xmediasaver.domain.MediaVariant
import com.example.xmediasaver.domain.TweetParseResult
import com.example.xmediasaver.domain.isH264CompatibleUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

class MediaExtractorRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) {
    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private const val FXTWITTER_USER_AGENT = "TweetSaver/1.0 (Android; OnePlus)"
        private const val SYNDICATION_BASE = "https://cdn.syndication.twimg.com/tweet-result"
        private const val FXTWITTER_BASE = "https://api.fxtwitter.com/status"

        /**
         * Verifies that the host ends with .twimg.com or .fxtwitter.com.
         */
        fun isHostAllowed(url: String): Boolean {
            return try {
                val host = URI(url).host?.lowercase(Locale.ROOT) ?: return false
                host == "twimg.com" || host.endsWith(".twimg.com") ||
                        host == "fxtwitter.com" || host.endsWith(".fxtwitter.com")
            } catch (e: Exception) {
                false
            }
        }

        /**
         * Checks whether a video URL uses WhatsApp-compatible H.264/AVC codec rather than AV1 or VP9.
         */
        fun isH264Preferred(url: String): Boolean = isH264CompatibleUrl(url)

        /**
         * Parses human-readable resolution from variant URL pattern or dimensions.
         */
        fun parseResolution(url: String, width: Int = 0, height: Int = 0): Pair<String, Pair<Int, Int>> {
            val regex = Regex("""/vid/(?:avc1|vp9|hevc|h264)?/?(\d+)x(\d+)/""", RegexOption.IGNORE_CASE)
            val match = regex.find(url)
            val w = match?.groupValues?.get(1)?.toIntOrNull() ?: width
            val h = match?.groupValues?.get(2)?.toIntOrNull() ?: height
            val minDim = if (w > 0 && h > 0) min(w, h) else max(w, h)

            val label = when {
                minDim >= 2160 -> "4K"
                minDim >= 1440 -> "1440p (2K)"
                minDim >= 1080 -> "1080p"
                minDim >= 720 -> "720p"
                minDim >= 480 -> "480p"
                minDim >= 360 -> "360p"
                minDim >= 240 -> "240p"
                minDim > 0 -> "${minDim}p"
                else -> "MP4"
            }
            return Pair(label, Pair(w, h))
        }
    }

    /**
     * Extracts media for a tweet ID using Syndication API, falling back to FxTwitter if needed.
     */
    suspend fun extractTweetMedia(tweetId: String): Result<TweetParseResult> = withContext(Dispatchers.IO) {
        val cleanTweetId = tweetId.trim()
        if (cleanTweetId.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Tweet ID cannot be empty"))
        }

        // 1. Try Syndication API
        val syndicationResult = runCatching { fetchFromSyndication(cleanTweetId) }
        if (syndicationResult.isSuccess) {
            val result = syndicationResult.getOrNull()
            if (result != null && result.media.isNotEmpty()) {
                val populated = runCatching { populateVariantSizes(result) }.getOrDefault(result)
                return@withContext Result.success(populated)
            }
        }

        // 2. Secondary Fallback: FxTwitter API
        val fxResult = runCatching { fetchFromFxTwitter(cleanTweetId) }
        if (fxResult.isSuccess) {
            val result = fxResult.getOrNull()
            if (result != null && result.media.isNotEmpty()) {
                val populated = runCatching { populateVariantSizes(result) }.getOrDefault(result)
                return@withContext Result.success(populated)
            }
        }

        val lastError = syndicationResult.exceptionOrNull()
            ?: fxResult.exceptionOrNull()
            ?: IllegalStateException("No media found for Tweet ID $cleanTweetId")
        Result.failure(lastError)
    }

    /**
     * Primary Syndication API fetch.
     */
    private fun fetchFromSyndication(tweetId: String): TweetParseResult {
        val token = SyndicationTokenGenerator.generateToken(tweetId)
        val url = "$SYNDICATION_BASE?id=$tweetId&lang=en&token=$token"

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()

        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Syndication API error: HTTP ${response.code}")
            }
            val body = response.body?.string() ?: throw IllegalStateException("Empty response body")
            val root = json.parseToJsonElement(body).jsonObject

            val text = root["text"]?.jsonPrimitive?.contentOrNull ?: ""
            val createdAt = root["created_at"]?.jsonPrimitive?.contentOrNull ?: ""
            val user = root["user"]?.jsonObject
            val authorName = user?.get("name")?.jsonPrimitive?.contentOrNull ?: "X User"
            val authorUsername = user?.get("screen_name")?.jsonPrimitive?.contentOrNull ?: ""
            val authorAvatarUrl = user?.get("profile_image_url_https")?.jsonPrimitive?.contentOrNull ?: ""

            val mediaDetails = root["mediaDetails"]?.jsonArray
                ?: root["quoted_tweet"]?.jsonObject?.get("mediaDetails")?.jsonArray
                ?: root["quoted_status"]?.jsonObject?.get("mediaDetails")?.jsonArray
                ?: root["retweeted_status"]?.jsonObject?.get("mediaDetails")?.jsonArray
                ?: JsonArray(emptyList())
            val mediaItems = mutableListOf<MediaItem>()

            for (element in mediaDetails) {
                val itemObj = element.jsonObject
                val typeStr = itemObj["type"]?.jsonPrimitive?.contentOrNull ?: ""
                val mediaId = itemObj["id_str"]?.jsonPrimitive?.contentOrNull
                    ?: itemObj["media_url_https"]?.jsonPrimitive?.contentOrNull
                    ?: java.util.UUID.randomUUID().toString()
                val previewUrl = itemObj["media_url_https"]?.jsonPrimitive?.contentOrNull ?: ""

                when (typeStr) {
                    "video" -> {
                        val videoInfo = itemObj["video_info"]?.jsonObject
                        val variantsArray = videoInfo?.get("variants")?.jsonArray ?: JsonArray(emptyList())

                        var hlsUrl: String? = null
                        val mp4Variants = mutableListOf<MediaVariant>()

                        for (v in variantsArray) {
                            val vObj = v.jsonObject
                            val contentType = vObj["content_type"]?.jsonPrimitive?.contentOrNull ?: ""
                            val vUrl = vObj["url"]?.jsonPrimitive?.contentOrNull ?: continue
                            val bitrate = vObj["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L

                            if (contentType == "application/x-mpegURL") {
                                hlsUrl = vUrl
                            } else if (contentType == "video/mp4") {
                                val (resLabel, dims) = parseResolution(vUrl)
                                mp4Variants.add(
                                    MediaVariant(
                                        url = vUrl,
                                        bitrate = bitrate,
                                        resolution = resLabel,
                                        width = dims.first,
                                        height = dims.second
                                    )
                                )
                            }
                        }

                        // Filter out AV1/VP9 whenever H.264 variants are available so WhatsApp never receives unsupported codecs
                        val h264Only = mp4Variants.filter { isH264Preferred(it.url) }
                        val finalVariants = (if (h264Only.isNotEmpty()) h264Only else mp4Variants)
                            .sortedByDescending { it.bitrate }

                        if (finalVariants.isNotEmpty()) {
                            mediaItems.add(
                                MediaItem(
                                    id = mediaId,
                                    type = MediaType.VIDEO,
                                    previewUrl = previewUrl,
                                    variants = finalVariants,
                                    hlsUrl = hlsUrl
                                )
                            )
                        }
                    }

                    "animated_gif" -> {
                        val videoInfo = itemObj["video_info"]?.jsonObject
                        val variantsArray = videoInfo?.get("variants")?.jsonArray ?: JsonArray(emptyList())
                        val mp4Variants = variantsArray.mapNotNull { it.jsonObject }
                            .filter { it["content_type"]?.jsonPrimitive?.contentOrNull == "video/mp4" }
                            .sortedWith(
                                compareByDescending<kotlinx.serialization.json.JsonObject> { isH264Preferred(it["url"]?.jsonPrimitive?.contentOrNull ?: "") }
                                    .thenByDescending { it["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L }
                            )
                        val mp4Variant = mp4Variants.firstOrNull() ?: variantsArray.firstOrNull()?.jsonObject

                        if (mp4Variant != null) {
                            val vUrl = mp4Variant["url"]?.jsonPrimitive?.contentOrNull ?: ""
                            val bitrate = mp4Variant["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L
                            val (_, dims) = parseResolution(vUrl)

                            mediaItems.add(
                                MediaItem(
                                    id = mediaId,
                                    type = MediaType.GIF,
                                    previewUrl = previewUrl,
                                    variants = listOf(
                                        MediaVariant(
                                            url = vUrl,
                                            bitrate = bitrate,
                                            resolution = "Animated GIF",
                                            width = dims.first,
                                            height = dims.second
                                        )
                                    )
                                )
                            )
                        }
                    }

                    "photo" -> {
                        // Append ?format=jpg&name=orig to request uncompressed original resolution
                        val origPhotoUrl = if (previewUrl.contains("?")) {
                            val base = previewUrl.substringBefore("?")
                            "$base?format=jpg&name=orig"
                        } else {
                            "$previewUrl?format=jpg&name=orig"
                        }

                        mediaItems.add(
                            MediaItem(
                                id = mediaId,
                                type = MediaType.PHOTO,
                                previewUrl = origPhotoUrl,
                                variants = listOf(
                                    MediaVariant(
                                        url = origPhotoUrl,
                                        bitrate = 0L,
                                        resolution = "Original Photo"
                                    )
                                )
                            )
                        )
                    }
                }
            }

            TweetParseResult(
                tweetId = tweetId,
                url = "https://x.com/i/status/$tweetId",
                authorName = authorName,
                authorUsername = authorUsername,
                authorAvatarUrl = authorAvatarUrl,
                text = text,
                createdAt = createdAt,
                media = mediaItems
            )
        }
    }

    /**
     * Secondary Fallback: FxTwitter API.
     */
    private fun fetchFromFxTwitter(tweetId: String): TweetParseResult {
        val url = "$FXTWITTER_BASE/$tweetId"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", FXTWITTER_USER_AGENT)
            .header("Accept", "application/json")
            .build()

        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("FxTwitter API error: HTTP ${response.code}")
            }
            val body = response.body?.string() ?: throw IllegalStateException("Empty response body")
            val root = json.parseToJsonElement(body).jsonObject
            val tweet = root["tweet"]?.jsonObject ?: throw IllegalStateException("Missing tweet in FxTwitter response")

            val text = tweet["text"]?.jsonPrimitive?.contentOrNull ?: ""
            val createdAt = tweet["created_at"]?.jsonPrimitive?.contentOrNull ?: ""
            val author = tweet["author"]?.jsonObject
            val authorName = author?.get("name")?.jsonPrimitive?.contentOrNull ?: "X User"
            val authorUsername = author?.get("screen_name")?.jsonPrimitive?.contentOrNull ?: ""
            val authorAvatarUrl = author?.get("avatar_url")?.jsonPrimitive?.contentOrNull ?: ""

            val targetTweet = if (tweet["media"]?.jsonObject?.isEmpty() != false && tweet["quote"] != null) {
                tweet["quote"]?.jsonObject ?: tweet
            } else {
                tweet
            }
            val mediaObj = targetTweet["media"]?.jsonObject ?: tweet["media"]?.jsonObject
            val mediaItems = mutableListOf<MediaItem>()

            // Parse videos
            val videos = mediaObj?.get("videos")?.jsonArray
            videos?.forEachIndexed { index, vElement ->
                val vObj = vElement.jsonObject
                val vUrl = vObj["url"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                val thumbUrl = vObj["thumbnail_url"]?.jsonPrimitive?.contentOrNull ?: ""
                val width = vObj["width"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0
                val height = vObj["height"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0
                val (resLabel, dims) = parseResolution(vUrl, width, height)

                val isGif = vUrl.contains("tweet_video") ||
                        vObj["format"]?.jsonPrimitive?.contentOrNull == "gif"

                if (isGif) {
                    mediaItems.add(
                        MediaItem(
                            id = "${tweetId}_gif_$index",
                            type = MediaType.GIF,
                            previewUrl = thumbUrl.ifEmpty { vUrl },
                            variants = listOf(
                                MediaVariant(
                                    url = vUrl,
                                    bitrate = 1L,
                                    resolution = "Animated GIF",
                                    width = dims.first,
                                    height = dims.second
                                )
                            )
                        )
                    )
                } else {
                    mediaItems.add(
                        MediaItem(
                            id = "${tweetId}_video_$index",
                            type = MediaType.VIDEO,
                            previewUrl = thumbUrl.ifEmpty { vUrl },
                            variants = listOf(
                                MediaVariant(
                                    url = vUrl,
                                    bitrate = 2L,
                                    resolution = resLabel,
                                    width = dims.first,
                                    height = dims.second
                                )
                            )
                        )
                    )
                }
            }

            // Parse photos
            val photos = mediaObj?.get("photos")?.jsonArray
            photos?.forEachIndexed { index, pElement ->
                val pObj = pElement.jsonObject
                val pUrl = pObj["url"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                val origUrl = if (pUrl.contains("?")) {
                    "${pUrl.substringBefore("?")}?format=jpg&name=orig"
                } else {
                    "$pUrl?format=jpg&name=orig"
                }

                mediaItems.add(
                    MediaItem(
                        id = "${tweetId}_photo_$index",
                        type = MediaType.PHOTO,
                        previewUrl = origUrl,
                        variants = listOf(
                            MediaVariant(
                                url = origUrl,
                                bitrate = 0L,
                                resolution = "Original Photo"
                            )
                        )
                    )
                )
            }

            TweetParseResult(
                tweetId = tweetId,
                url = "https://x.com/i/status/$tweetId",
                authorName = authorName,
                authorUsername = authorUsername,
                authorAvatarUrl = authorAvatarUrl,
                text = text,
                createdAt = createdAt,
                media = mediaItems
            )
        }
    }

    /**
     * Executes parallel HEAD preflights to resolve content length in bytes for variants.
     */
    private suspend fun populateVariantSizes(result: TweetParseResult): TweetParseResult = coroutineScope {
        val updatedMedia = result.media.map { item ->
            val updatedVariants = item.variants.map { variant ->
                async(Dispatchers.IO) {
                    val size = preflightFileSize(variant.url)
                    variant.copy(contentLengthBytes = size)
                }
            }.awaitAll()
            item.copy(variants = updatedVariants)
        }
        result.copy(media = updatedMedia)
    }

    private val preflightClient = client.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    /**
     * Parallel HTTP HEAD request to determine file size.
     */
    suspend fun preflightFileSize(url: String): Long? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", USER_AGENT)
                .build()

            preflightClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    response.header("Content-Length")?.toLongOrNull()
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }
}
