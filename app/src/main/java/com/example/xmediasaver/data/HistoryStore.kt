package com.example.xmediasaver.data

import android.content.Context
import android.content.SharedPreferences
import com.example.xmediasaver.domain.OutputFormat
import com.example.xmediasaver.domain.TweetParseResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class HistoryStore(context: Context) {
    companion object {
        private const val PREFS_NAME = "xmediasaver_prefs"
        private const val KEY_AUTO_SAVE = "key_auto_save_on_share"
        private const val KEY_HISTORY = "key_history_json"
        private const val KEY_REMEMBER_FORMAT = "key_remember_format"
        private const val KEY_PREFERRED_FORMAT = "key_preferred_format"
        private const val MAX_HISTORY_ITEMS = 50
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val _historyFlow = MutableStateFlow<List<TweetParseResult>>(loadHistory())
    val historyFlow: StateFlow<List<TweetParseResult>> = _historyFlow.asStateFlow()

    private val _autoSaveFlow = MutableStateFlow(isAutoSaveEnabled())
    val autoSaveFlow: StateFlow<Boolean> = _autoSaveFlow.asStateFlow()

    private val _rememberFormatFlow = MutableStateFlow(isRememberFormatEnabled())
    val rememberFormatFlow: StateFlow<Boolean> = _rememberFormatFlow.asStateFlow()

    private val _preferredFormatFlow = MutableStateFlow(getPreferredFormat())
    val preferredFormatFlow: StateFlow<OutputFormat?> = _preferredFormatFlow.asStateFlow()

    fun isRememberFormatEnabled(): Boolean = prefs.getBoolean(KEY_REMEMBER_FORMAT, false)

    fun getPreferredFormat(): OutputFormat? {
        if (!isRememberFormatEnabled()) return null
        val raw = prefs.getString(KEY_PREFERRED_FORMAT, null) ?: return null
        if (raw == "WHATSAPP_MP4" || raw == "GIF") return OutputFormat.MP4
        if (raw == "WHATSAPP_STICKER_WEBP") {
            // Reset if previously set to experimental sticker format
            resetPreferredFormat()
            return null
        }
        return runCatching { OutputFormat.valueOf(raw) }.getOrNull()
    }

    fun setPreferredFormat(format: OutputFormat?, remember: Boolean) {
        prefs.edit().apply {
            putBoolean(KEY_REMEMBER_FORMAT, remember)
            if (format != null && remember) {
                putString(KEY_PREFERRED_FORMAT, format.name)
            } else {
                remove(KEY_PREFERRED_FORMAT)
            }
        }.apply()
        _rememberFormatFlow.value = remember
        _preferredFormatFlow.value = if (remember) format else null
    }

    fun resetPreferredFormat() {
        setPreferredFormat(null, false)
    }

    fun isAutoSaveEnabled(): Boolean {
        return prefs.getBoolean(KEY_AUTO_SAVE, true)
    }

    fun setAutoSaveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SAVE, enabled).apply()
        _autoSaveFlow.value = enabled
    }

    fun addHistoryItem(item: TweetParseResult) {
        val current = _historyFlow.value.toMutableList()
        current.removeAll { it.tweetId == item.tweetId }
        current.add(0, item)
        val trimmed = if (current.size > MAX_HISTORY_ITEMS) current.subList(0, MAX_HISTORY_ITEMS) else current
        saveHistory(trimmed)
        _historyFlow.value = trimmed
    }

    fun removeHistoryItem(tweetId: String) {
        val current = _historyFlow.value.filterNot { it.tweetId == tweetId }
        saveHistory(current)
        _historyFlow.value = current
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
        _historyFlow.value = emptyList()
    }

    private fun loadHistory(): List<TweetParseResult> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<TweetParseResult>>(raw)
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveHistory(items: List<TweetParseResult>) {
        try {
            val encoded = json.encodeToString(items)
            prefs.edit().putString(KEY_HISTORY, encoded).apply()
        } catch (_: Exception) {
        }
    }
}
