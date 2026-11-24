package com.example.xmediasaver

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.xmediasaver.data.FileShareHelper
import com.example.xmediasaver.data.HistoryStore
import com.example.xmediasaver.data.MediaExtractorRepository
import com.example.xmediasaver.data.MediaStoreSaver
import com.example.xmediasaver.ui.HomeScreen
import com.example.xmediasaver.ui.theme.XMediaSaverTheme

class MainActivity : ComponentActivity() {

    private val repository by lazy { MediaExtractorRepository() }
    private val saver by lazy { MediaStoreSaver(applicationContext) }
    private val historyStore by lazy { HistoryStore(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Thread { FileShareHelper.cleanOldShareFiles(applicationContext) }.start()
        setContent {
            XMediaSaverTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    HomeScreen(
                        repository = repository,
                        saver = saver,
                        historyStore = historyStore
                    )
                }
            }
        }
    }
}
