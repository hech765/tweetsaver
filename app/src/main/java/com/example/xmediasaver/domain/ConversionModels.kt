package com.example.xmediasaver.domain

import android.net.Uri
import java.io.File

/**
 * Output format choices presented to the user at download time.
 */
enum class OutputFormat(
    val title: String,
    val subtitle: String,
    val extension: String,
    val mimeType: String,
    val isExperimental: Boolean = false
) {
    MP4(
        title = "Video (MP4)",
        subtitle = "WhatsApp-ready MP4 with audio",
        extension = "mp4",
        mimeType = "video/mp4"
    ),
    PHOTO(
        title = "Original Photo",
        subtitle = "Full resolution JPEG image",
        extension = "jpg",
        mimeType = "image/jpeg"
    )
}

/**
 * Typed failure reasons for actionable, specific user-facing errors.
 */
enum class FailureReason(val userMessage: String) {
    NETWORK("Network error while downloading media. Please check your connection and retry."),
    UNSUPPORTED_SOURCE("Unsupported media source format or container layout."),
    DECODE_FAILED("Failed to decode video frames on device. The video stream may be corrupt."),
    ENCODE_FAILED("Failed to encode media into requested format."),
    STORAGE_WRITE_FAILED("Unable to save media into device storage. Check available space and permissions."),
    OUT_OF_MEMORY("Device ran low on memory during conversion. Try a shorter clip or save as MP4.")
}

/**
 * Result of a media conversion operation.
 */
sealed interface ConversionResult {
    data class Success(
        val mediaStoreUri: Uri,
        val fileProviderUri: Uri,
        val mimeType: String,
        val outputFile: File,
        val outputFormat: OutputFormat
    ) : ConversionResult

    data class Failure(
        val reason: FailureReason,
        val message: String,
        val cause: Throwable? = null
    ) : ConversionResult
}

/**
 * Strategy interface for format conversion.
 */
interface MediaConverter {
    suspend fun convert(
        sourceFile: File,
        tweetId: String,
        durationMs: Long,
        isGif: Boolean = false,
        onProgress: suspend (Float) -> Unit
    ): ConversionResult
}
