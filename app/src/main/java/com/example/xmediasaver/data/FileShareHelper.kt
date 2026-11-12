package com.example.xmediasaver.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

object FileShareHelper {

    private const val TAG = "TweetSaver/share"

    /**
     * Resolves a secure FileProvider content:// URI for direct app-to-app sharing.
     */
    fun getFileProviderUri(context: Context, file: File): Uri {
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    /**
     * Grants temporary read permission to a specific target package.
     */
    fun grantUriReadPermission(context: Context, uri: Uri, targetPackage: String) {
        try {
            context.grantUriPermission(
                targetPackage,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to grant URI permission to $targetPackage: ${e.message}")
        }
    }

    /**
     * Creates a standard system chooser share intent with full ClipData and permissions.
     * Natively delegates to WhatsApp, Instagram, Telegram, Drive, and all installed sharing targets.
     */
    fun createGenericShareIntent(context: Context, file: File, mimeType: String): Intent {
        val uri = getFileProviderUri(context, file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share via").apply {
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        grantChooserPermissions(context, intent, uri)
        return chooser
    }

    /**
     * Creates an Intent to open the media file in the user's default gallery/player.
     */
    fun createOpenFileIntent(context: Context, file: File, mimeType: String): Intent {
        val uri = getFileProviderUri(context, file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        grantChooserPermissions(context, intent, uri)
        return intent
    }

    private fun grantChooserPermissions(context: Context, targetIntent: Intent, uri: Uri) {
        // Pre-grant URI read permissions directly to primary messaging targets
        val commonPackages = listOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "com.instagram.android"
        )
        for (pkg in commonPackages) {
            grantUriReadPermission(context, uri, pkg)
        }

        try {
            val resInfoList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.queryIntentActivities(
                    targetIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentActivities(targetIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            for (resolveInfo in resInfoList) {
                val pkg = resolveInfo.activityInfo.packageName
                grantUriReadPermission(context, uri, pkg)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to grant chooser target permissions: ${e.message}")
        }
    }

    /**
     * Cleans up share cache files older than 24 hours to manage disk space.
     */
    fun cleanOldShareFiles(context: Context) {
        try {
            val shareDir = File(context.cacheDir, "shares")
            if (shareDir.exists()) {
                val now = System.currentTimeMillis()
                shareDir.listFiles()?.forEach { f ->
                    if (now - f.lastModified() > 24 * 60 * 60 * 1000L) {
                        f.delete()
                    }
                }
            }
        } catch (_: Exception) {}
    }
}
