package com.example.xmediasaver.domain

import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
enum class MediaType {
    VIDEO,
    GIF,
    PHOTO
}

@Serializable
data class MediaVariant(
    val url: String,
    val bitrate: Long = 0L,
    val resolution: String,
    val width: Int = 0,
    val height: Int = 0,
    val contentLengthBytes: Long? = null
) {
    val formattedSize: String
        get() = contentLengthBytes?.let { formatBytes(it) } ?: ""

    val displayLabel: String
        get() {
            val size = formattedSize
            return if (size.isNotEmpty()) "$resolution • $size" else resolution
        }
}

@Serializable
data class MediaItem(
    val id: String,
    val type: MediaType,
    val previewUrl: String,
    val variants: List<MediaVariant>,
    val hlsUrl: String? = null
) {
    /**
     * Best quality WhatsApp-compatible variant (H.264/AVC preferred over AV1/VP9, highest bitrate).
     */
    val bestVariant: MediaVariant?
        get() = variants
            .sortedWith(
                compareByDescending<MediaVariant> { isH264CompatibleUrl(it.url) }
                    .thenByDescending { it.bitrate }
            )
            .firstOrNull()
}

fun isH264CompatibleUrl(url: String): Boolean {
    val lower = url.lowercase(Locale.ROOT)
    return !lower.contains("/av01/") &&
        !lower.contains("/vp9/") &&
        !lower.contains("/vp09/") &&
        !lower.contains("av01")
}

@Serializable
data class TweetParseResult(
    val tweetId: String,
    val url: String,
    val authorName: String,
    val authorUsername: String,
    val authorAvatarUrl: String,
    val text: String,
    val createdAt: String = "",
    val media: List<MediaItem> = emptyList()
)

data class DownloadProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val percentage: Int
)

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val progress: DownloadProgress) : DownloadState
    data class Success(val savedUri: String, val filename: String) : DownloadState
    data class Error(val message: String) : DownloadState
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return ""
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.1f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
        else -> "$bytes B"
    }
}
