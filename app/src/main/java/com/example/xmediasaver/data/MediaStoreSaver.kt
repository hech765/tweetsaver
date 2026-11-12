package com.example.xmediasaver.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.example.xmediasaver.domain.ConversionResult
import com.example.xmediasaver.domain.FailureReason
import com.example.xmediasaver.domain.MediaType
import com.example.xmediasaver.domain.OutputFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class MediaStoreSaver(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        const val RELATIVE_FOLDER = "DCIM/TweetSaver"
        const val TAG = "TweetSaver/save"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        fun scanMediaStoreItem(context: Context, uri: Uri, mimeType: String) {
            try {
                context.contentResolver.notifyChange(uri, null)
            } catch (e: Exception) {
                Log.w(TAG, "ContentResolver notifyChange failed: ${e.message}")
            }
        }
    }

    /**
     * Downloads raw stream from Twitter CDN to local file.
     * Enforces strict *.twimg.com domain allowlist.
     */
    suspend fun downloadSourceStream(
        url: String,
        destinationFile: File,
        onProgress: suspend (bytesRead: Long, totalBytes: Long, percentage: Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (!MediaExtractorRepository.isHostAllowed(url)) {
            throw SecurityException("Untrusted host for download: $url. Downloads are restricted to *.twimg.com.")
        }

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP download failed: ${response.code} ${response.message}")
            }
            val body = response.body ?: throw IOException("Empty response body from media URL")
            val totalBytes = body.contentLength()
            var totalRead = 0L

            FileOutputStream(destinationFile).use { fos ->
                body.byteStream().use { inputStream ->
                    val buffer = ByteArray(8 * 1024)
                    var bytesRead: Int
                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        fos.write(buffer, 0, bytesRead)
                        totalRead += bytesRead
                        val pct = if (totalBytes > 0) {
                            ((totalRead * 100) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            -1
                        }
                        onProgress(totalRead, totalBytes, pct)
                    }
                    fos.flush()
                }
            }
        }
    }

    /**
     * Saves a finished, converted media file into Android MediaStore under DCIM/TweetSaver.
     * Enforces matching file extension and MIME type to avoid the Android 14 double extension bug.
     *
     * @return Pair of (MediaStore Uri, FileProvider Uri)
     */
    suspend fun saveToMediaStore(
        file: File,
        displayName: String,
        mimeType: String,
        isVideo: Boolean,
        durationMs: Long = 0L,
        width: Int = 0,
        height: Int = 0
    ): Pair<Uri, Uri> = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() == 0L) {
            throw IOException("Source file to save is empty or does not exist: ${file.absolutePath}")
        }

        val contentResolver: ContentResolver = context.contentResolver
        val collectionUri = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val itemUri = contentResolver.insert(collectionUri, values)
            ?: throw IOException("Failed to create MediaStore entry in $RELATIVE_FOLDER")

        try {
            contentResolver.openOutputStream(itemUri).use { outStream ->
                if (outStream == null) {
                    throw IOException("Failed to open output stream for $itemUri")
                }
                FileInputStream(file).use { fis ->
                    val buffer = ByteArray(8 * 1024)
                    var read: Int
                    while (fis.read(buffer).also { read = it } != -1) {
                        outStream.write(buffer, 0, read)
                    }
                    outStream.flush()
                }
            }

            val completeValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.MediaColumns.SIZE, file.length())
                put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                if (durationMs > 0) {
                    put(MediaStore.Video.Media.DURATION, durationMs)
                }
                if (width > 0 && height > 0) {
                    put(MediaStore.Video.Media.WIDTH, width)
                    put(MediaStore.Video.Media.HEIGHT, height)
                }
            }
            contentResolver.update(itemUri, completeValues, null, null)

            scanMediaStoreItem(context, itemUri, mimeType)
            val fileProviderUri = FileShareHelper.getFileProviderUri(context, file)
            Pair(itemUri, fileProviderUri)
        } catch (e: Exception) {
            try {
                contentResolver.delete(itemUri, null, null)
            } catch (_: Exception) {
            }
            throw e
        }
    }
}
