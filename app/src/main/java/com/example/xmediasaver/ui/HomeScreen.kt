package com.example.xmediasaver.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import com.example.xmediasaver.data.TweetUrlParser
import com.example.xmediasaver.domain.MediaItem
import com.example.xmediasaver.domain.MediaType
import com.example.xmediasaver.domain.MediaVariant
import com.example.xmediasaver.domain.OutputFormat
import com.example.xmediasaver.domain.TweetParseResult
import com.example.xmediasaver.ui.theme.TwitterBlue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    repository: MediaExtractorRepository,
    saver: MediaStoreSaver,
    historyStore: HistoryStore
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val pipeline = remember { DownloadPipeline(context, saver) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var inputText by remember { mutableStateOf("") }
    var isExtracting by remember { mutableStateOf(false) }
    var parseErrorMessage by remember { mutableStateOf<String?>(null) }
    var extractedList by remember { mutableStateOf<List<TweetParseResult>>(emptyList()) }

    val historyList by historyStore.historyFlow.collectAsState()
    val autoSaveEnabled by historyStore.autoSaveFlow.collectAsState()

    // Download state map: Key is "tweetId_variantUrl"
    val downloadStatusMap = remember { mutableStateMapOf<String, String>() }

    fun executeDownloadWithFormat(
        tweet: TweetParseResult,
        item: MediaItem,
        variant: MediaVariant,
        format: OutputFormat
    ) {
        val key = "${tweet.tweetId}_${variant.url}"
        if (downloadStatusMap.containsKey(key)) return
        scope.launch {
            try {
                pipeline.processMedia(
                    tweetId = tweet.tweetId,
                    mediaType = item.type,
                    mediaUrl = variant.url,
                    format = format
                ).collect { pipelineState ->
                    when (pipelineState) {
                        is DownloadPipeline.PipelineState.Downloading -> {
                            val pct = pipelineState.percentage
                            downloadStatusMap[key] = if (pct >= 0) "$pct%" else "Downloading..."
                        }
                        is DownloadPipeline.PipelineState.Converting -> {
                            val pct = (pipelineState.progress * 100).toInt().coerceIn(0, 100)
                            downloadStatusMap[key] = "Converting ($pct%)..."
                        }
                        is DownloadPipeline.PipelineState.Saving -> {
                            downloadStatusMap[key] = "Saving..."
                        }
                        is DownloadPipeline.PipelineState.Success -> {
                            downloadStatusMap.remove(key)
                            historyStore.addHistoryItem(tweet)
                            val res = pipelineState.result

                            snackbarHostState.currentSnackbarData?.dismiss()
                            val snackbarResult = snackbarHostState.showSnackbar(
                                message = "Saved to DCIM/TweetSaver (${res.outputFormat.extension.uppercase()})",
                                actionLabel = "Share",
                                duration = SnackbarDuration.Long
                            )
                            if (snackbarResult == SnackbarResult.ActionPerformed) {
                                runCatching {
                                    val intent = FileShareHelper.createGenericShareIntent(
                                        context,
                                        res.outputFile,
                                        res.mimeType
                                    )
                                    context.startActivity(intent)
                                }.onFailure { err ->
                                    Toast.makeText(context, "Could not share file: ${err.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        is DownloadPipeline.PipelineState.Error -> {
                            downloadStatusMap.remove(key)
                            val err = pipelineState.failure
                            Toast.makeText(context, err.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } catch (e: Exception) {
                downloadStatusMap.remove(key)
                Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun initiateDownload(tweet: TweetParseResult, item: MediaItem, variant: MediaVariant) {
        val format = if (item.type == MediaType.PHOTO) OutputFormat.PHOTO else OutputFormat.MP4
        executeDownloadWithFormat(tweet, item, variant, format)
    }

    fun downloadAllItems(tweet: TweetParseResult) {
        scope.launch {
            for (item in tweet.media) {
                val variant = item.bestVariant ?: continue
                val format = if (item.type == MediaType.PHOTO) OutputFormat.PHOTO else OutputFormat.MP4
                executeDownloadWithFormat(tweet, item, variant, format)
            }
        }
    }

    fun parseInputUrls() {
        val tweetIds = TweetUrlParser.extractAllTweetIds(inputText)
        if (tweetIds.isEmpty()) {
            parseErrorMessage = "No valid X / Twitter post links found. Example: https://x.com/user/status/123456789"
            return
        }

        parseErrorMessage = null
        scope.launch {
            isExtracting = true
            try {
                val results = tweetIds.chunked(3).flatMap { chunk ->
                    chunk.map { id ->
                        async { repository.extractTweetMedia(id).getOrNull() }
                    }.awaitAll()
                }.filterNotNull()

                if (results.isEmpty()) {
                    parseErrorMessage = "Could not extract media from the provided links. Ensure the posts are public and contain video, GIF, or photo media."
                } else {
                    extractedList = results
                    results.forEach { historyStore.addHistoryItem(it) }
                }
            } finally {
                isExtracting = false
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "TweetSaver",
                            fontWeight = FontWeight.Bold,
                            color = TwitterBlue
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Media Saver",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Downloader") },
                    icon = { Icon(Icons.Default.Download, contentDescription = null) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("History (${historyList.size})") },
                    icon = { Icon(Icons.Default.History, contentDescription = null) }
                )
            }

            // Quick Settings Bar: Auto-save toggle
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-save on Share",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (autoSaveEnabled) "Saves immediately on share" else "Shows quality picker on share",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Switch(
                        checked = autoSaveEnabled,
                        onCheckedChange = { historyStore.setAutoSaveEnabled(it) }
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            if (selectedTab == 0) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Input Card
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "Paste X (Twitter) Post Links",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(8.dp))

                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = {
                                        inputText = it
                                        parseErrorMessage = null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text("https://x.com/user/status/1234567890...") },
                                    minLines = 3,
                                    maxLines = 6,
                                    trailingIcon = {
                                        if (inputText.isNotEmpty()) {
                                            IconButton(onClick = {
                                                inputText = ""
                                                parseErrorMessage = null
                                            }) {
                                                Icon(Icons.Default.Clear, contentDescription = "Clear")
                                            }
                                        }
                                    }
                                )

                                Spacer(modifier = Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val clip = clipboardManager.getText()?.text ?: ""
                                            if (clip.isNotEmpty()) {
                                                inputText = if (inputText.isBlank()) clip else "$inputText\n$clip"
                                                parseErrorMessage = null
                                            } else {
                                                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Paste")
                                    }

                                    Button(
                                        onClick = { parseInputUrls() },
                                        modifier = Modifier.weight(1.5f),
                                        enabled = !isExtracting && inputText.isNotBlank(),
                                        colors = ButtonDefaults.buttonColors(containerColor = TwitterBlue)
                                    ) {
                                        if (isExtracting) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                strokeWidth = 2.dp
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text("Resolving...")
                                        } else {
                                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Parse Media")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Inline Parse Error Card
                    parseErrorMessage?.let { errMsg ->
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = errMsg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    }

                    // Extracted Results List or Quick-Start Guide
                    if (extractedList.isNotEmpty()) {
                        item {
                            Text(
                                text = "Resolved Posts (${extractedList.size})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        items(extractedList, key = { it.tweetId }) { tweet ->
                            TweetResultCard(
                                tweet = tweet,
                                downloadStatusMap = downloadStatusMap,
                                onDownloadVariant = { item, variant ->
                                    initiateDownload(tweet, item, variant)
                                },
                                onSaveAll = { downloadAllItems(tweet) }
                            )
                        }
                    } else if (!isExtracting && parseErrorMessage == null) {
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = null,
                                        tint = TwitterBlue,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "WhatsApp-Ready Media Saver",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Share any post directly from X to TweetSaver, or paste one or more tweet URLs above. Videos & GIFs are automatically saved in DCIM/TweetSaver as WhatsApp-compatible H.264 MP4s.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // History Tab
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Recently Parsed Media",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (historyList.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = { historyStore.clearHistory() },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Clear All")
                                }
                            }
                        }
                    }

                    if (historyList.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No download history yet.\nShare from X or parse URLs above.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                )
                            }
                        }
                    } else {
                        items(historyList, key = { it.tweetId }) { tweet ->
                            TweetResultCard(
                                tweet = tweet,
                                downloadStatusMap = downloadStatusMap,
                                onDownloadVariant = { item, variant ->
                                    initiateDownload(tweet, item, variant)
                                },
                                onSaveAll = { downloadAllItems(tweet) },
                                onRemove = { historyStore.removeHistoryItem(tweet.tweetId) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TweetResultCard(
    tweet: TweetParseResult,
    downloadStatusMap: Map<String, String>,
    onDownloadVariant: (MediaItem, MediaVariant) -> Unit,
    onSaveAll: () -> Unit,
    onRemove: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Author row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (tweet.authorAvatarUrl.isNotEmpty()) {
                    AsyncImage(
                        model = tweet.authorAvatarUrl,
                        contentDescription = "Avatar",
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                    Spacer(modifier = Modifier.width(10.dp))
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
                if (onRemove != null) {
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Remove from history",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        )
                    }
                }
            }

            if (tweet.text.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = tweet.text,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Media Items
            tweet.media.forEachIndexed { _, item ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (item.previewUrl.isNotEmpty()) {
                                AsyncImage(
                                    model = item.previewUrl,
                                    contentDescription = "Preview",
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                    contentScale = ContentScale.Crop
                                )
                                Spacer(modifier = Modifier.width(10.dp))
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

                        Spacer(modifier = Modifier.height(8.dp))

                        // Variant Chips
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item.variants.forEach { variant ->
                                val key = "${tweet.tweetId}_${variant.url}"
                                val status = downloadStatusMap[key]

                                if (status != null) {
                                    FilledTonalButton(
                                        onClick = {},
                                        enabled = false,
                                        contentPadding = ButtonDefaults.TextButtonContentPadding
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(13.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(status, fontSize = 12.sp)
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = { onDownloadVariant(item, variant) },
                                        contentPadding = ButtonDefaults.TextButtonContentPadding
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(text = variant.displayLabel, fontSize = 12.sp)
                                    }
                                }
                            }

                            item.hlsUrl?.let { hls ->
                                OutlinedButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(hls))
                                        Toast.makeText(context, "HLS .m3u8 copied to clipboard", Toast.LENGTH_SHORT).show()
                                    },
                                    contentPadding = ButtonDefaults.TextButtonContentPadding
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Copy HLS", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            if (tweet.media.size > 1) {
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onSaveAll,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = TwitterBlue)
                ) {
                    Icon(imageVector = Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save All Media (${tweet.media.size})")
                }
            }
        }
    }
}
