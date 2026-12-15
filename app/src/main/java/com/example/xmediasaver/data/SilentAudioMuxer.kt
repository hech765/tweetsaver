package com.example.xmediasaver.data

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer

/**
 * Ensures MP4 video files contain a valid audio track for WhatsApp compatibility.
 * Twitter/X GIFs are silent MP4s with 0 audio streams, which triggers "File format not supported"
 * on WhatsApp media compressors that require an audio demuxer track.
 *
 * This utility muxes a silent AAC audio track with the existing video stream in pure Android SDK
 * without re-encoding the video frames (preserving 100% visual fidelity at near-instant speed).
 */
object SilentAudioMuxer {

    private const val TAG = "TweetSaver/audio"
    private const val TIMEOUT_US = 10_000L

    /**
     * Checks if the source video contains at least one audio track.
     */
    fun hasAudioTrack(sourceFile: File): Boolean {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return false
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(sourceFile.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    return true
                }
            }
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed to check audio track: ${e.message}")
            false
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {}
        }
    }

    /**
     * Ensures the MP4 video file has an audio track for full WhatsApp compatibility.
     * If the video is silent (like Twitter GIFs), it generates a silent AAC audio track
     * matching the video's exact duration and muxes it together with the original video track.
     *
     * Features:
     * - Monotonic PTS protection on both tracks (prevents B-frame timestamp reversal crashes)
     * - Strict temporal interleaving of audio and video chunks for valid container structure
     *
     * @return true if a silent audio track was added, false if already has audio or failed.
     */
    fun addSilentAudioTrackIfNeeded(sourceFile: File, outputFile: File): Boolean {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return false

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var audioEncoder: MediaCodec? = null
        var muxerStarted = false

        return try {
            extractor.setDataSource(sourceFile.absolutePath)

            var videoTrackIndex = -1
            var audioTrackIndex = -1

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/") && videoTrackIndex == -1) {
                    videoTrackIndex = i
                } else if (mime.startsWith("audio/") && audioTrackIndex == -1) {
                    audioTrackIndex = i
                }
            }

            // If source already has an audio track, no need to add silent audio
            if (audioTrackIndex != -1) {
                Log.d(TAG, "Source file already contains an audio track. Preserving original audio.")
                return false
            }

            if (videoTrackIndex == -1) {
                Log.w(TAG, "No video track found in source file.")
                return false
            }

            val videoFormat = extractor.getTrackFormat(videoTrackIndex)
            // Strip non-muxer keys like track-id that cause MediaMuxer.addTrack to fail on Android 14
            if (videoFormat.containsKey("track-id")) {
                videoFormat.removeKey("track-id")
            }

            val rawDurationUs = if (videoFormat.containsKey(MediaFormat.KEY_DURATION)) {
                videoFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                2_000_000L // 2 seconds fallback
            }
            val durationUs = if (rawDurationUs > 0) rawDurationUs else 2_000_000L

            extractor.selectTrack(videoTrackIndex)

            // Setup MediaMuxer
            if (outputFile.exists()) {
                outputFile.delete()
            }
            val newMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                newMuxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            }
            muxer = newMuxer

            val sampleRate = 44100
            val channelCount = 2
            val aacBitrate = 96000

            val audioFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                channelCount
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, aacBitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            audioEncoder = encoder
            encoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val maxVideoBufSize = if (videoFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(4 * 1024 * 1024)
            } else {
                4 * 1024 * 1024
            }
            val videoBuffer = ByteBuffer.allocateDirect(maxVideoBufSize)
            val videoBufferInfo = MediaCodec.BufferInfo()

            val audioBufferInfo = MediaCodec.BufferInfo()
            val zeroPcm = ByteArray(4096) // 1024 stereo 16-bit zero samples

            val muxerVideoTrack = newMuxer.addTrack(videoFormat)
            var muxerAudioTrack = -1

            var audioPtsUs = 0L
            var lastAudioPtsUs = -1L
            var lastVideoPtsUs = -1L
            var inputEos = false
            var outputEos = false
            var hasMoreVideo = true

            fun drainVideoUpTo(targetPtsUs: Long) {
                if (!muxerStarted || !hasMoreVideo) return
                while (hasMoreVideo) {
                    val sampleTime = extractor.sampleTime
                    if (sampleTime < 0) {
                        hasMoreVideo = false
                        break
                    }
                    if (targetPtsUs in 0 until sampleTime) {
                        break
                    }

                    videoBuffer.clear()
                    val sampleSize = extractor.readSampleData(videoBuffer, 0)
                    if (sampleSize < 0) {
                        hasMoreVideo = false
                        break
                    }

                    val safePts = if (sampleTime > lastVideoPtsUs) sampleTime else lastVideoPtsUs + 1L
                    lastVideoPtsUs = safePts

                    videoBuffer.position(0)
                    videoBuffer.limit(sampleSize)

                    var bufferFlags = 0
                    val sampleFlags = extractor.sampleFlags
                    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        bufferFlags = bufferFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                    }
                    if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                        bufferFlags = bufferFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                    }

                    videoBufferInfo.offset = 0
                    videoBufferInfo.size = sampleSize
                    videoBufferInfo.presentationTimeUs = safePts
                    videoBufferInfo.flags = bufferFlags

                    newMuxer.writeSampleData(muxerVideoTrack, videoBuffer, videoBufferInfo)
                    extractor.advance()
                }
            }

            // Interleave audio encoding and video copying chronologically
            while (!outputEos) {
                if (!inputEos) {
                    val inputBufferIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputBufferIndex >= 0) {
                        val inputBuffer = encoder.getInputBuffer(inputBufferIndex)
                        if (inputBuffer != null) {
                            inputBuffer.clear()
                            if (audioPtsUs >= durationUs) {
                                encoder.queueInputBuffer(
                                    inputBufferIndex, 0, 0, audioPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputEos = true
                            } else {
                                val bytesToWrite = minOf(inputBuffer.remaining(), zeroPcm.size)
                                inputBuffer.put(zeroPcm, 0, bytesToWrite)
                                encoder.queueInputBuffer(
                                    inputBufferIndex, 0, bytesToWrite, audioPtsUs, 0
                                )
                                val samplesPerChannel = bytesToWrite / (2 * channelCount)
                                val frameDurationUs = (samplesPerChannel * 1_000_000L) / sampleRate
                                audioPtsUs += frameDurationUs
                            }
                        }
                    }
                }

                val outIndex = encoder.dequeueOutputBuffer(audioBufferInfo, TIMEOUT_US)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        val newAudioFormat = encoder.outputFormat
                        muxerAudioTrack = newMuxer.addTrack(newAudioFormat)
                        newMuxer.start()
                        muxerStarted = true
                    }
                } else if (outIndex >= 0) {
                    val encodedBuffer = encoder.getOutputBuffer(outIndex)
                    if (encodedBuffer != null && muxerStarted && audioBufferInfo.size > 0) {
                        if ((audioBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            drainVideoUpTo(audioBufferInfo.presentationTimeUs)

                            val safeAudioPts = if (audioBufferInfo.presentationTimeUs > lastAudioPtsUs) {
                                audioBufferInfo.presentationTimeUs
                            } else {
                                lastAudioPtsUs + 1L
                            }
                            lastAudioPtsUs = safeAudioPts
                            audioBufferInfo.presentationTimeUs = safeAudioPts

                            encodedBuffer.position(audioBufferInfo.offset)
                            encodedBuffer.limit(audioBufferInfo.offset + audioBufferInfo.size)
                            newMuxer.writeSampleData(muxerAudioTrack, encodedBuffer, audioBufferInfo)
                        }
                    }
                    if ((audioBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputEos = true
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                }
            }

            drainVideoUpTo(-1L)

            if (muxerStarted) {
                newMuxer.stop()
                muxerStarted = false
            }

            Log.d(TAG, "Silent audio track muxed successfully! File size: ${outputFile.length()} bytes")
            outputFile.exists() && outputFile.length() > 0
        } catch (e: Exception) {
            Log.w(TAG, "Silent audio muxing failed: ${e.message}", e)
            if (outputFile.exists()) {
                outputFile.delete()
            }
            false
        } finally {
            try {
                audioEncoder?.stop()
                audioEncoder?.release()
            } catch (_: Exception) {}
            try {
                if (muxerStarted) {
                    muxer?.stop()
                }
            } catch (_: Exception) {}
            try {
                muxer?.release()
            } catch (_: Exception) {}
            try {
                extractor.release()
            } catch (_: Exception) {}
        }
    }
}
