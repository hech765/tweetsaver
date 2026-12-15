package com.example.xmediasaver.data

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem as Media3MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Probes and hardware-transcodes Twitter/X GIFs and incompatible videos into
 * WhatsApp-safe H.264 Baseline Profile (0 B-frames, yuv420p, mod-16 dimensions) MP4 files.
 */
object WhatsAppTranscoder {

    private const val TAG = "TweetSaver/transcode"

    data class VideoProbe(
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val videoMime: String,
        val width: Int,
        val height: Int,
        val rotation: Int
    )

    fun probeVideo(sourceFile: File): VideoProbe {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return VideoProbe(
                hasVideo = false,
                hasAudio = false,
                videoMime = "",
                width = 0,
                height = 0,
                rotation = 0
            )
        }

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(sourceFile.absolutePath)
            var hasVideo = false
            var hasAudio = false
            var videoMime = ""
            var width = 0
            var height = 0
            var rotation = 0

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/") && !hasVideo) {
                    hasVideo = true
                    videoMime = mime
                    width = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
                    height = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
                    rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }

            VideoProbe(
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                videoMime = videoMime,
                width = width,
                height = height,
                rotation = rotation
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to probe video: ${e.message}")
            VideoProbe(
                hasVideo = false,
                hasAudio = false,
                videoMime = "",
                width = 0,
                height = 0,
                rotation = 0
            )
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {}
        }
    }

    /**
     * Scales down to maxDim while preserving aspect ratio, then rounds both dimensions
     * to the nearest multiple of 16 (clamped to 64..maxDim) for strict H.264 compatibility.
     */
    fun alignDimensions(rawWidth: Int, rawHeight: Int, maxDim: Int = 1280): Pair<Int, Int> {
        if (rawWidth <= 0 || rawHeight <= 0) {
            return Pair(480, 480)
        }

        val maxSide = maxOf(rawWidth, rawHeight)
        val scale = if (maxSide > maxDim) maxDim.toDouble() / maxSide.toDouble() else 1.0
        val scaledW = (rawWidth * scale).roundToInt()
        val scaledH = (rawHeight * scale).roundToInt()

        val alignedW = (((scaledW + 8) / 16) * 16).coerceIn(64, maxDim)
        val alignedH = (((scaledH + 8) / 16) * 16).coerceIn(64, maxDim)
        return Pair(alignedW, alignedH)
    }

    /**
     * Returns true if the media must be re-encoded for reliable WhatsApp compatibility:
     * - Twitter GIFs (always H.264 Main with B-frames and non-standard timing/dimensions)
     * - Videos without an audio track (or non-AVC codec like AV1/HEVC/VP9)
     * - Videos with non-mod-16 dimensions
     */
    fun needsTranscode(probe: VideoProbe, isGif: Boolean): Boolean {
        if (isGif) return true
        if (!probe.hasAudio) return true
        if (!probe.videoMime.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true)) return true
        if (probe.width <= 0 || probe.height <= 0) return true
        return (probe.width % 16 != 0) || (probe.height % 16 != 0)
    }

    @OptIn(UnstableApi::class)
    suspend fun transcodeToWhatsAppMp4(
        context: Context,
        sourceFile: File,
        outputFile: File,
        onProgress: suspend (Float) -> Unit
    ): Boolean = withContext(Dispatchers.Main) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return@withContext false

        val probe = probeVideo(sourceFile)
        val isRotated = (probe.rotation % 180) != 0
        val displayW = if (isRotated) probe.height else probe.width
        val displayH = if (isRotated) probe.width else probe.height
        val (alignedW, alignedH) = alignDimensions(displayW, displayH)

        if (outputFile.exists()) {
            outputFile.delete()
        }

        val deferred = CompletableDeferred<Boolean>()
        val presentation = Presentation.createForWidthAndHeight(
            alignedW,
            alignedH,
            Presentation.LAYOUT_SCALE_TO_FIT
        )
        val effects = Effects(emptyList(), listOf(presentation))
        val editedMediaItem = EditedMediaItem.Builder(Media3MediaItem.fromUri(Uri.fromFile(sourceFile)))
            .setEffects(effects)
            .build()

        val videoEncoderSettings = VideoEncoderSettings.Builder()
            .setEncodingProfileLevel(
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline,
                MediaCodecInfo.CodecProfileLevel.AVCLevel31
            )
            .build()
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(videoEncoderSettings)
            .setEnableFallback(true)
            .build()

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                deferred.complete(true)
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                Log.e(TAG, "Media3 Transformer error (${exportException.errorCode}): ${exportException.message}", exportException)
                deferred.complete(false)
            }
        }

        val transformer = Transformer.Builder(context)
            .setEncoderFactory(encoderFactory)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(listener)
            .build()

        val progressHolder = ProgressHolder()
        val pollingJob = launch(Dispatchers.Main) {
            while (!deferred.isCompleted) {
                val state = transformer.getProgress(progressHolder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress((progressHolder.progress / 100f).coerceIn(0f, 1f))
                }
                delay(150L)
            }
        }

        try {
            transformer.start(editedMediaItem, outputFile.absolutePath)
            val success = deferred.await()
            if (success) {
                onProgress(1f)
            }
            success && outputFile.exists() && outputFile.length() > 0L
        } finally {
            pollingJob.cancel()
            if (!deferred.isCompleted) {
                try {
                    transformer.cancel()
                } catch (_: Exception) {}
            }
        }
    }
}
