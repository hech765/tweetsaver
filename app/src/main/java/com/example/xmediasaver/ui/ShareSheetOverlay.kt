package com.example.xmediasaver.ui

import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.xmediasaver.data.DownloadPipeline
import com.example.xmediasaver.data.FileShareHelper
import com.example.xmediasaver.data.HistoryStore
import com.example.xmediasaver.data.MediaExtractorRepository
import com.example.xmediasaver.data.MediaStoreSaver
import com.example.xmediasaver.domain.ConversionResult
import com.example.xmediasaver.domain.DownloadProgress
import com.example.xmediasaver.domain.FailureReason
import com.example.xmediasaver.domain.MediaItem
import com.example.xmediasaver.domain.MediaType
import com.example.xmediasaver.domain.MediaVariant
import com.example.xmediasaver.domain.OutputFormat
import com.example.xmediasaver.domain.TweetParseResult
import com.example.xmediasaver.domain.formatBytes
import com.example.xmediasaver.ui.theme.TwitterBlue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface ShareSheetState {
    data object Extracting : ShareSheetState
    data class Ready(val result: TweetParseResult) : ShareSheetState
    data class Downloading(
        val result: TweetParseResult,
        val format: OutputFormat,
        val progress: DownloadProgress,
        val statusMessage: String
    ) : ShareSheetState
    data class Converting(
        val result: TweetParseResult,
        val format: OutputFormat,
        val progressPercent: Int,
        val statusMessage: String
    ) : ShareSheetState
    data class Success(
        val result: TweetParseResult,
        val successResult: ConversionResult.Success,
        val message: String
    ) : ShareSheetState
    data class Error(
        val result: TweetParseResult?,
        val item: MediaItem?,
        val variant: MediaVariant?,
        val failedFormat: OutputFormat?,
        val reason: FailureReason,
        val message: String
    ) : ShareSheetState
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShareSheetOverlay(
    tweetId: String,
    repository: MediaExtractorRepository,
    saver: MediaStoreSaver,
    historyStore: HistoryStore,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val pipeline = remember { DownloadPipeline(context, saver) }
    var state by remember { mutableStateOf<ShareSheetState>(ShareSheetState.Extracting) }
    val autoSave = remember { historyStore.isAutoSaveEnabled() }

    suspend fun runPipelineSingle(
        tweet: TweetParseResult,
        item: MediaItem,
        variant: MediaVariant,
        format: OutputFormat,
        batchPrefix: String = ""
    ): ConversionResult.Success? {
        var successResult: ConversionResult.Success? = null
        var failureResult: ConversionResult.Failure? = null

        val prefix = if (batchPrefix.isNotEmpty()) "$batchPrefix " else ""
        state = ShareSheetState.Downloading(
            result = tweet,
            format = format,
            progress = DownloadProgress(0L, 0L, 0),
            statusMessage = "${prefix}Downloading ${format.title}..."
        )

        pipeline.processMedia(
            tweetId = tweet.tweetId,
            mediaType = item.type,
            mediaUrl = variant.url,
            format = format
        ).collect { pipelineState ->
            when (pipelineState) {
                is DownloadPipeline.PipelineState.Downloading -> {
                    state = ShareSheetState.Downloading(
                        result = tweet,
                        format = format,
                        progress = DownloadProgress(
                            pipelineState.bytesDownloaded,
                            pipelineState.totalBytes,
                            pipelineState.percentage
                        ),
                        statusMessage = if (pipelineState.percentage >= 0) {
                            "${prefix}Downloading ${format.title} (${pipelineState.percentage}%)"
                        } else {
                            "${prefix}Downloading ${format.title}..."
                        }
                    )
                }

                is DownloadPipeline.PipelineState.Converting -> {
                    val pct = (pipelineState.progress * 100).toInt().coerceIn(0, 100)
                    state = ShareSheetState.Converting(
                        result = tweet,
                        format = format,
                        progressPercent = pct,
                        statusMessage = when (format) {
                            OutputFormat.MP4 -> "${prefix}Transcoding WhatsApp-ready MP4..."
                            OutputFormat.PHOTO -> "${prefix}Saving original photo..."
                        }
                    )
                }

                is DownloadPipeline.PipelineState.Saving -> {
                    state = ShareSheetState.Converting(
                        result = tweet,
                        format = format,
                        progressPercent = 95,
                        statusMessage = "$prefix${pipelineState.message}"
                    )
                }

                is DownloadPipeline.PipelineState.Success -> {
                    successResult = pipelineState.result
                }

                is DownloadPipeline.PipelineState.Error -> {
                    failureResult = pipelineState.failure
                }
            }
        }

        val err = failureResult
        if (err != null) {
            state = ShareSheetState.Error(
                result = tweet,
                item = item,
                variant = variant,
                failedFormat = format,
                reason = err.reason,
                message = err.message
            )
            return null
        }

        return successResult
    }

    fun executePipeline(
        tweet: TweetParseResult,
        item: MediaItem,
        variant: MediaVariant,
        format: OutputFormat,
        autoDismissAfter: Boolean = false
    ) {
        scope.launch {
            try {
                val res = runPipelineSingle(tweet, item, variant, format) ?: return@launch
                historyStore.addHistoryItem(tweet)
                state = ShareSheetState.Success(
                    result = tweet,
                    successResult = res,
                    message = "Saved to DCIM/TweetSaver"
                )
                Toast.makeText(context, "Saved to DCIM/TweetSaver", Toast.LENGTH_SHORT).show()
                if (autoDismissAfter) {
                    delay(700L)
                    onDismiss()
                }
            } catch (e: Throwable) {
                Log.e("TweetSaver/share", "Pipeline crashed: ${e.message}", e)
                state = ShareSheetState.Error(
                    result = tweet,
                    item = item,
                    variant = variant,
                    failedFormat = format,
                    reason = FailureReason.ENCODE_FAILED,
                    message = e.message ?: "An unexpected download error occurred"
                )
            }
        }
    }

    fun initiateDownload(tweet: TweetParseResult, item: MediaItem, variant: MediaVariant) {
        val format = if (item.type == MediaType.PHOTO) OutputFormat.PHOTO else OutputFormat.MP4
        executePipeline(tweet, item, variant, format, autoDismissAfter = false)
    }

    fun executeBatch(result: TweetParseResult, autoDismissAfter: Boolean) {
        scope.launch {
            val targets = result.media.mapNotNull { item ->
                val variant = item.bestVariant ?: return@mapNotNull null
                val format = if (item.type == MediaType.PHOTO) OutputFormat.PHOTO else OutputFormat.MP4
                Triple(item, variant, format)
            }
            if (targets.isEmpty()) {
                state = ShareSheetState.Error(
                    result = result,
                    item = null,
                    variant = null,
                    failedFormat = null,
                    reason = FailureReason.UNSUPPORTED_SOURCE,
                    message = "No downloadable media variants found for this post"
                )
                return@launch
            }

            if (targets.size == 1) {
                val (item, variant, format) = targets.first()
                executePipeline(result, item, variant, format, autoDismissAfter = autoDismissAfter)
                return@launch
            }

            var savedCount = 0
            var lastSuccess: ConversionResult.Success? = null
            try {
                targets.forEachIndexed { index, (item, variant, format) ->
                    val prefix = "[${index + 1}/${targets.size}]"
                    val res = runPipelineSingle(result, item, variant, format, batchPrefix = prefix)
                    if (res == null) {
                        return@launch
                    }
                    lastSuccess = res
                    savedCount++
                }

                val finalSuccess = lastSuccess ?: return@launch
                historyStore.addHistoryItem(result)
                val summary = "Saved $savedCount items to DCIM/TweetSaver"
                state = ShareSheetState.Success(
                    result = result,
                    successResult = finalSuccess,
                    message = summary
                )
                Toast.makeText(context, summary, Toast.LENGTH_SHORT).show()
                if (autoDismissAfter) {
                    delay(700L)
                    onDismiss()
                }
            } catch (e: Throwable) {
                Log.e("TweetSaver/share", "Batch pipeline crashed: ${e.message}", e)
                state = ShareSheetState.Error(
                    result = result,
                    item = null,
                    variant = null,
                    failedFormat = null,
                    reason = FailureReason.ENCODE_FAILED,
                    message = e.message ?: "An unexpected batch download error occurred"
                )
            }
        }
    }

    LaunchedEffect(tweetId) {
        state = ShareSheetState.Extracting
        try {
            val extractResult = repository.extractTweetMedia(tweetId)
            if (extractResult.isSuccess) {
                val tweetResult = extractResult.getOrThrow()
                if (autoSave && tweetResult.media.isNotEmpty()) {
                    executeBatch(tweetResult, autoDismissAfter = true)
                } else {
                    state = ShareSheetState.Ready(tweetResult)
                }
            } else {
                state = ShareSheetState.Error(
                    result = null,
                    item = null,
                    variant = null,
                    failedFormat = null,
                    reason = FailureReason.NETWORK,
                    message = extractResult.exceptionOrNull()?.message ?: "Unable to resolve media for tweet"
                )
            }
        } catch (e: Throwable) {
            Log.e("TweetSaver/share", "Extraction uncaught error: ${e.message}", e)
            state = ShareSheetState.Error(
                result = null,
                item = null,
                variant = null,
                failedFormat = null,
                reason = FailureReason.NETWORK,
                message = e.message ?: "Failed to resolve media"
            )
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            when (val curr = state) {
                is ShareSheetState.Extracting -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(44.dp),
                        color = TwitterBlue
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Resolving X Media...",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Preflighting stream variants & sizes",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                }

                is ShareSheetState.Downloading -> {
                    LinearProgressIndicator(
                        progress = {
                            if (curr.progress.percentage >= 0) curr.progress.percentage / 100f else 0.5f
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = TwitterBlue
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = curr.statusMessage,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    val readStr = formatBytes(curr.progress.bytesDownloaded)
                    val totalStr = formatBytes(curr.progress.totalBytes)
                    val subtitle = if (readStr.isNotEmpty() && totalStr.isNotEmpty()) {
                        "$readStr / $totalStr"
                    } else if (readStr.isNotEmpty()) {
                        readStr
                    } else {
                        "Streaming to device cache..."
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                }

                is ShareSheetState.Converting -> {
                    LinearProgressIndicator(
                        progress = { curr.progressPercent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = TwitterBlue
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = curr.statusMessage,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Processing frames off main thread",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                }

                is ShareSheetState.Success -> {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Success",
                        tint = TwitterBlue,
                        modifier = Modifier.size(52.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = curr.message,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Format: ${curr.successResult.outputFormat.title}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                    Spacer(modifier = Modifier.height(20.dp))

                    // Action Buttons: Open, Share via System Chooser, Done
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    try {
                                        val intent = FileShareHelper.createOpenFileIntent(
                                            context,
                                            curr.successResult.outputFile,
                                            curr.successResult.mimeType
                                        )
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        Log.e("TweetSaver/share", "Failed to open file: ${e.message}", e)
                                        Toast.makeText(context, "Could not open file: ${e.message}", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open")
                            }

                            Button(
                                onClick = {
                                    try {
                                        val intent = FileShareHelper.createGenericShareIntent(
                                            context,
                                            curr.successResult.outputFile,
                                            curr.successResult.mimeType
                                        )
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        Log.e("TweetSaver/share", "Failed to share file: ${e.message}", e)
                                        Toast.makeText(context, "Could not share file: ${e.message}", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = TwitterBlue)
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share via")
                            }
                        }

                        Button(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColors()
                        ) {
                            Text("Done")
                        }
                    }
                }

                is ShareSheetState.Error -> {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = "Error",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Operation Failed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = curr.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(18.dp))

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (curr.result != null && curr.item != null && curr.variant != null) {
                            // Retry button
                            Button(
                                onClick = {
                                    val format = curr.failedFormat ?: OutputFormat.MP4
                                    executePipeline(curr.result, curr.item, curr.variant, format)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = TwitterBlue)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry")
                            }
                        }

                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Close")
                        }
                    }
                }

                is ShareSheetState.Ready -> {
                    val tweet = curr.result

                    // Header: Author details
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (tweet.authorAvatarUrl.isNotEmpty()) {
                            AsyncImage(
                                model = tweet.authorAvatarUrl,
                                contentDescription = "Author Avatar",
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape),
                                contentScale = ContentScale.Crop
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tweet.authorName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (tweet.authorUsername.isNotEmpty()) {
                                Text(
                                    text = "@${tweet.authorUsername}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                )
                            }
                        }
                    }

                    if (tweet.text.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = tweet.text,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Media items list
                    tweet.media.forEachIndexed { _, item ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (item.previewUrl.isNotEmpty()) {
                                        AsyncImage(
                                            model = item.previewUrl,
                                            contentDescription = "Media Preview",
                                            modifier = Modifier
                                                .size(64.dp)
                                                .clip(RoundedCornerShape(8.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        val badge = when (item.type) {
                                            MediaType.VIDEO -> "VIDEO • MP4"
                                            MediaType.GIF -> "GIF • MP4 (WhatsApp-ready)"
                                            MediaType.PHOTO -> "PHOTO • JPG"
                                        }
                                        Text(
                                            text = badge,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = TwitterBlue
                                        )
                                        Text(
                                            text = "${item.variants.size} options available",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // Variant Buttons / Chips
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    item.variants.forEach { variant ->
                                        FilledTonalButton(
                                            onClick = { initiateDownload(tweet, item, variant) },
                                            contentPadding = ButtonDefaults.TextButtonContentPadding
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Download,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = variant.displayLabel,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }

                                    // HLS Copy button if m3u8 exists
                                    item.hlsUrl?.let { hls ->
                                        OutlinedButton(
                                            onClick = {
                                                clipboardManager.setText(AnnotatedString(hls))
                                                Toast.makeText(
                                                    context,
                                                    "HLS .m3u8 URL copied to clipboard",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            },
                                            contentPadding = ButtonDefaults.TextButtonContentPadding
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ContentCopy,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Copy HLS .m3u8", fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (tweet.media.size > 1) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { executeBatch(tweet, autoDismissAfter = false) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = TwitterBlue)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save All Media (${tweet.media.size})")
                        }
                    }
                }
            }
        }
    }
}
