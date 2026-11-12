package com.example.xmediasaver.data.converters

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.xmediasaver.data.MediaStoreSaver
import com.example.xmediasaver.data.Mp4FastStartRemuxer
import com.example.xmediasaver.data.SilentAudioMuxer
import com.example.xmediasaver.domain.ConversionResult
import com.example.xmediasaver.domain.FailureReason
import com.example.xmediasaver.domain.MediaConverter
import com.example.xmediasaver.domain.OutputFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

class Mp4Converter(
    private val context: Context,
    private val saver: MediaStoreSaver
) : MediaConverter {

    companion object {
        private const val TAG = "TweetSaver/convert"
    }

    override suspend fun convert(
        sourceFile: File,
        tweetId: String,
        durationMs: Long,
        onProgress: suspend (Float) -> Unit
    ): ConversionResult = withContext(Dispatchers.Default) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return@withContext ConversionResult.Failure(
                reason = FailureReason.UNSUPPORTED_SOURCE,
                message = "Source video file is missing or empty"
            )
        }

        onProgress(0.1f)
        val timestamp = System.currentTimeMillis()
        val uniqueSuffix = abs(sourceFile.name.hashCode()).toString().take(6)
        val cacheDir = context.externalCacheDir ?: context.cacheDir
        val audioMuxedFile = File(cacheDir, "temp_audio_${tweetId}_${uniqueSuffix}_$timestamp.mp4")
        val fastStartFile = File(cacheDir, "temp_faststart_${tweetId}_${uniqueSuffix}_$timestamp.mp4")

        // Dedicated persistent directory for FileProvider sharing
        val shareDir = File(context.cacheDir, "shares").apply { mkdirs() }
        val finalSharedFile = File(shareDir, "X_VIDEO_${tweetId}_${uniqueSuffix}_$timestamp.mp4")

        try {
            // 1. WhatsApp Compatibility: Ensure video has an audio track
            // Twitter GIFs and silent clips lack audio tracks, which causes WhatsApp to reject them
            // with "file format not supported". We mux in a silent AAC track if none is detected.
            onProgress(0.25f)
            val fileWithAudio = try {
                val hasAudio = SilentAudioMuxer.hasAudioTrack(sourceFile)
                if (!hasAudio) {
                    Log.i(TAG, "Video has no audio track. Adding silent AAC audio decoy track for WhatsApp compatibility.")
                    val muxed = SilentAudioMuxer.addSilentAudioTrackIfNeeded(sourceFile, audioMuxedFile)
                    if (muxed && audioMuxedFile.exists() && audioMuxedFile.length() > 0) {
                        Log.i(TAG, "Successfully added silent AAC track. Size: ${audioMuxedFile.length()} bytes")
                        audioMuxedFile
                    } else {
                        Log.w(TAG, "Silent audio muxing returned false or produced empty file; falling back to sourceFile")
                        sourceFile
                    }
                } else {
                    Log.d(TAG, "Source video already has an audio track; preserving stream")
                    sourceFile
                }
            } catch (e: Exception) {
                Log.w(TAG, "Audio check/mux warning: ${e.message}, using sourceFile", e)
                sourceFile
            }

            // 2. Relocate moov atom to front (FastStart for instant playback)
            onProgress(0.5f)
            val remuxed = try {
                Mp4FastStartRemuxer.process(fileWithAudio, fastStartFile)
            } catch (e: Exception) {
                Log.w(TAG, "Mp4FastStartRemuxer warning: ${e.message}, using audio-ready stream", e)
                false
            }
            onProgress(0.7f)

            val readyFile = if (remuxed && fastStartFile.exists() && fastStartFile.length() > 0) {
                fastStartFile
            } else {
                fileWithAudio
            }

            // 3. Copy to shares folder so FileProvider always serves a valid file
            readyFile.copyTo(finalSharedFile, overwrite = true)

            // 4. Extract duration, width, height for instant MediaStore indexing
            var actualDuration = durationMs
            var width = 0
            var height = 0
            try {
                val retriever = MediaMetadataRetriever()
                ParcelFileDescriptor.open(finalSharedFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    retriever.setDataSource(pfd.fileDescriptor, 0L, finalSharedFile.length())
                }
                val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                if (d > 0) actualDuration = d
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                retriever.release()
            } catch (e: Exception) {
                Log.w(TAG, "MediaMetadataRetriever warning during metadata read: ${e.message}")
            }

            onProgress(0.85f)

            // 5. Save to MediaStore under DCIM/TweetSaver
            val displayName = "X_VIDEO_${tweetId}_${uniqueSuffix}_$timestamp.mp4"
            val (mediaStoreUri, fileProviderUri) = saver.saveToMediaStore(
                file = finalSharedFile,
                displayName = displayName,
                mimeType = "video/mp4",
                isVideo = true,
                durationMs = actualDuration,
                width = width,
                height = height
            )

            onProgress(1.0f)
            ConversionResult.Success(
                mediaStoreUri = mediaStoreUri,
                fileProviderUri = fileProviderUri,
                mimeType = "video/mp4",
                outputFile = finalSharedFile,
                outputFormat = OutputFormat.MP4
            )
        } catch (e: Exception) {
            Log.e(TAG, "Mp4Converter failed: ${e.message}", e)
            ConversionResult.Failure(
                reason = FailureReason.STORAGE_WRITE_FAILED,
                message = e.message ?: "Failed to save MP4 video",
                cause = e
            )
        } finally {
            if (audioMuxedFile.exists()) {
                audioMuxedFile.delete()
            }
            if (fastStartFile.exists()) {
                fastStartFile.delete()
            }
        }
    }
}
