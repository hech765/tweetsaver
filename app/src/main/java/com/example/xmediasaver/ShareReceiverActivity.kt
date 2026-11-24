package com.example.xmediasaver

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.example.xmediasaver.data.FileShareHelper
import com.example.xmediasaver.data.HistoryStore
import com.example.xmediasaver.data.MediaExtractorRepository
import com.example.xmediasaver.data.MediaStoreSaver
import com.example.xmediasaver.data.TweetUrlParser
import com.example.xmediasaver.ui.ShareSheetOverlay
import com.example.xmediasaver.ui.theme.XMediaSaverTheme

class ShareReceiverActivity : ComponentActivity() {

    private val repository by lazy { MediaExtractorRepository() }
    private val saver by lazy { MediaStoreSaver(applicationContext) }
    private val historyStore by lazy { HistoryStore(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Thread { FileShareHelper.cleanOldShareFiles(applicationContext) }.start()
        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(shareIntent: Intent?) {
        val sharedText = extractSharedText(shareIntent)
        val tweetId = sharedText?.let { TweetUrlParser.extractFirstTweetId(it) }

        if (tweetId == null) {
            Toast.makeText(this, "No valid X/Twitter link found in shared content", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        setContent {
            XMediaSaverTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    ShareSheetOverlay(
                        tweetId = tweetId,
                        repository = repository,
                        saver = saver,
                        historyStore = historyStore,
                        onDismiss = { finish() }
                    )
                }
            }
        }
    }

    private fun extractSharedText(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!text.isNullOrBlank()) return text
            val charSeq = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            if (!charSeq.isNullOrBlank()) return charSeq.toString()
        }
        return null
    }
}
