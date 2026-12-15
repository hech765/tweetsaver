package com.example.xmediasaver.data.converters

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.xmediasaver.data.MediaStoreSaver
import com.example.xmediasaver.data.Mp4FastStartRemuxer
import com.example.xmediasaver.data.SilentAudioMuxer
import com.example.xmediasaver.data.WhatsAppTranscoder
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
        isGif: Boolean,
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
        val transcodedFile = File(cacheDir, "temp_transcode_${tweetId}_${uniqueSuffix}_$timestamp.mp4")
        val audioMuxedFile = File(cacheDir, "temp_audio_${tweetId}_${uniqueSuffix}_$timestamp.mp4")
        val fastStartFile = File(cacheDir, "temp_faststart_${tweetId}_${uniqueSuffix}_$timestamp.mp4")

        // Dedicated persistent directory for FileProvider sharing
        val shareDir = File(context.cacheDir, "shares").apply { mkdirs() }
        val finalSharedFile = File(shareDir, "X_VIDEO_${tweetId}_${uniqueSuffix}_$timestamp.mp4")

        try {
            // 1. WhatsApp Compatibility: Transcode Twitter GIFs (H.264 Main + B-frames + non-mod-16 dims)
            // or non-AVC/non-mod-16 streams into clean H.264 Baseline Profile (0 B-frames, yuv420p)
            val probe = WhatsAppTranscoder.probeVideo(sourceFile)
            val videoReadyFile = if (WhatsAppTranscoder.needsTranscode(probe, isGif)) {
                try {
                    Log.i(TAG, "Transcoding to WhatsApp-safe H.264 Baseline (isGif=$isGif, mime=${probe.videoMime}, ${probe.width}x${probe.height})")
                    val ok = WhatsAppTranscoder.transcodeToWhatsAppMp4(context, sourceFile, transcodedFile) { p ->
                        onProgress(0.10f + p * 0.45f)
                    }
                    if (ok && transcodedFile.exists() && transcodedFile.length() > 0) {
                        Log.i(TAG, "Media3 transcode succeeded. Size: ${transcodedFile.length()} bytes")
                        transcodedFile
                    } else {
                        Log.w(TAG, "Media3 transcode returned false or empty file; falling back to sourceFile")
                        sourceFile
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Media3 transcode failed: ${e.message}; falling back to sourceFile", e)
                    sourceFile
                }
            } else {
                Log.d(TAG, "Source is already WhatsApp-compatible H.264 (${probe.width}x${probe.height}) with audio; skipping transcode")
                sourceFile
            }
            onProgress(0.55f)

            // 2. Ensure video has a stereo AAC audio track
            val fileWithAudio = try {
                val hasAudio = SilentAudioMuxer.hasAudioTrack(videoReadyFile)
                if (!hasAudio) {
                    Log.i(TAG, "Video has no audio track. Adding silent stereo AAC-LC audio track.")
                    val muxed = SilentAudioMuxer.addSilentAudioTrackIfNeeded(videoReadyFile, audioMuxedFile)
                    if (muxed && audioMuxedFile.exists() && audioMuxedFile.length() > 0) {
                        Log.i(TAG, "Successfully added silent AAC track. Size: ${audioMuxedFile.length()} bytes")
                        audioMuxedFile
                    } else {
                        Log.w(TAG, "Silent audio muxing returned false or produced empty file; falling back to videoReadyFile")
                        videoReadyFile
                    }
                } else {
                    Log.d(TAG, "Video already has an audio track; preserving stream")
                    videoReadyFile
                }
            } catch (e: Exception) {
                Log.w(TAG, "Audio check/mux warning: ${e.message}, using videoReadyFile", e)
                videoReadyFile
            }
            onProgress(0.72f)

            // 3. Relocate moov atom to front (FastStart for instant playback & WhatsApp parsing)
            val remuxed = try {
                Mp4FastStartRemuxer.process(fileWithAudio, fastStartFile)
            } catch (e: Exception) {
                Log.w(TAG, "Mp4FastStartRemuxer warning: ${e.message}, using audio-ready stream", e)
                false
            }
            onProgress(0.8f)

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
            if (transcodedFile.exists()) {
                transcodedFile.delete()
            }
            if (audioMuxedFile.exists()) {
                audioMuxedFile.delete()
            }
            if (fastStartFile.exists()) {
                fastStartFile.delete()
            }
        }
    }
}
