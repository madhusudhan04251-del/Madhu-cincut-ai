package com.example.media

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast

object MediaShareHelper {

    fun openVideoDirectlyOnPhone(context: Context, videoUri: Uri) {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(videoUri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(viewIntent, "Open 4K Video on Phone").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(chooser)
        }.onFailure {
            Toast.makeText(context, "No video player found to open this file.", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareToYouTube(
        context: Context,
        videoUri: Uri,
        title: String,
        tags: List<String>,
    ) {
        val caption = buildShareCaption(title, tags)
        val youtubePackage = "com.google.android.youtube"
        val isYouTubeInstalled = runCatching {
            context.packageManager.getPackageInfo(youtubePackage, PackageManager.PackageInfoFlags.of(0))
            true
        }.getOrElse {
            runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(youtubePackage, 0)
                true
            }.getOrDefault(false)
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, videoUri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, caption)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (isYouTubeInstalled) {
                setPackage(youtubePackage)
            }
        }

        runCatching {
            if (isYouTubeInstalled) {
                shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(shareIntent)
            } else {
                val chooser = Intent.createChooser(shareIntent, "Upload to YouTube or Social App").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }
        }.onFailure {
            shareToAllSocialApps(context, videoUri, title, tags)
        }
    }

    fun shareToAllSocialApps(
        context: Context,
        videoUri: Uri,
        title: String,
        tags: List<String>,
    ) {
        val caption = buildShareCaption(title, tags)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, videoUri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, caption)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share Video to Social Apps").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(chooser)
        }.onFailure {
            Toast.makeText(context, "Unable to open share sheet for this video.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildShareCaption(title: String, tags: List<String>): String {
        val hashTags = tags.take(6).joinToString(" ") { "#${it.removePrefix("#")}" }
        return "$title\n\n$hashTags".trim()
    }
}
