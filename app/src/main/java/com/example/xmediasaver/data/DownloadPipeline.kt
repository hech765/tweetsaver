package com.example.xmediasaver.data

import android.content.Context
import android.util.Log
import com.example.xmediasaver.data.converters.Mp4Converter
import com.example.xmediasaver.domain.ConversionResult
import com.example.xmediasaver.domain.FailureReason
import com.example.xmediasaver.domain.MediaType
import com.example.xmediasaver.domain.OutputFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import java.io.File
import kotlin.math.abs

class DownloadPipeline(
    private val context: Context,
    val saver: MediaStoreSaver = MediaStoreSaver(context)
) {
    companion object {
        private const val TAG = "TweetSaver/pipeline"
    }

    private val mp4Converter = Mp4Converter(context, saver)

    sealed interface PipelineState {
        data class Downloading(val bytesDownloaded: Long, val totalBytes: Long, val percentage: Int) : PipelineState
        data class Converting(val progress: Float, val format: OutputFormat) : PipelineState
        data class Saving(val message: String) : PipelineState
        data class Success(val result: ConversionResult.Success) : PipelineState
        data class Error(val failure: ConversionResult.Failure) : PipelineState
    }

    /**
     * Executes the download and conversion pipeline with observable progress states.
     */
    fun processMedia(
        tweetId: String,
        mediaType: MediaType,
        mediaUrl: String,
        format: OutputFormat = OutputFormat.MP4,
        durationMs: Long = 0L
    ): Flow<PipelineState> = channelFlow {
        val timestamp = System.currentTimeMillis()
        val cacheDir = context.externalCacheDir ?: context.cacheDir

        if (mediaType == MediaType.PHOTO) {
            // Direct photo download & save with unique identifier to prevent multi-photo collisions
            val photoSuffix = abs(mediaUrl.hashCode()).toString().take(6)
            val displayName = "X_PHOTO_${tweetId}_${photoSuffix}_$timestamp.jpg"
            val tempPhotoFile = File(cacheDir, "temp_photo_${tweetId}_${photoSuffix}_$timestamp.jpg")

            try {
                send(PipelineState.Downloading(0L, 100L, 0))
                saver.downloadSourceStream(mediaUrl, tempPhotoFile) { read, total, pct ->
                    send(PipelineState.Downloading(read, total, pct))
                }

                send(PipelineState.Saving("Saving photo to gallery..."))
                val shareDir = File(context.cacheDir, "shares").apply { mkdirs() }
                val sharedPhotoFile = File(shareDir, displayName)
                tempPhotoFile.copyTo(sharedPhotoFile, overwrite = true)

                val (mediaStoreUri, fileProviderUri) = saver.saveToMediaStore(
                    file = sharedPhotoFile,
                    displayName = displayName,
                    mimeType = "image/jpeg",
                    isVideo = false
                )

                send(
                    PipelineState.Success(
                        ConversionResult.Success(
                            mediaStoreUri = mediaStoreUri,
                            fileProviderUri = fileProviderUri,
                            mimeType = "image/jpeg",
                            outputFile = sharedPhotoFile,
                            outputFormat = OutputFormat.PHOTO
                        )
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "Photo download failed: ${e.message}", e)
                send(
                    PipelineState.Error(
                        ConversionResult.Failure(
                            reason = FailureReason.NETWORK,
                            message = e.message ?: "Failed to download photo",
                            cause = e
                        )
                    )
                )
            } finally {
                if (tempPhotoFile.exists()) tempPhotoFile.delete()
            }
            return@channelFlow
        }

        // For Videos and GIFs
        val videoSuffix = abs(mediaUrl.hashCode()).toString().take(6)
        val sourceTempFile = File(cacheDir, "source_${tweetId}_${videoSuffix}_$timestamp.mp4")
        try {
            // 1. Downloading phase
            send(PipelineState.Downloading(0L, 100L, 0))
            try {
                saver.downloadSourceStream(mediaUrl, sourceTempFile) { read, total, pct ->
                    send(PipelineState.Downloading(read, total, pct))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Source download failed: ${e.message}", e)
                send(
                    PipelineState.Error(
                        ConversionResult.Failure(
                            reason = FailureReason.NETWORK,
                            message = FailureReason.NETWORK.userMessage,
                            cause = e
                        )
                    )
                )
                return@channelFlow
            }

            // 2. Converting phase (H.264 Baseline transcode if needed, silent AAC muxing, and FastStart)
            send(PipelineState.Converting(0.05f, format))
            val conversionResult = mp4Converter.convert(
                sourceFile = sourceTempFile,
                tweetId = tweetId,
                durationMs = durationMs,
                isGif = (mediaType == MediaType.GIF)
            ) { progress ->
                send(PipelineState.Converting(progress, format))
            }

            // 3. Final state
            when (conversionResult) {
                is ConversionResult.Success -> {
                    send(PipelineState.Saving("Finalizing MediaStore entry..."))
                    send(PipelineState.Success(conversionResult))
                }
                is ConversionResult.Failure -> {
                    send(PipelineState.Error(conversionResult))
                }
            }
        } finally {
            if (sourceTempFile.exists()) {
                sourceTempFile.delete()
            }
        }
    }
}
