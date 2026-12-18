package com.example.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.example.data.model.EditAspectRatio
import com.example.data.model.ExportResolution
import com.example.data.model.TimelineNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "VideoEditComposer"

data class VideoExportResult(
    val contentUri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val usedResolution: ExportResolution,
    val downgradedFrom4K: Boolean = false,
)

@UnstableApi
object VideoEditComposer {

    suspend fun composeAndExportToPhone(
        context: Context,
        title: String,
        timelineNodes: List<TimelineNode>,
        musicUri: Uri,
        targetResolution: ExportResolution,
        aspectRatio: EditAspectRatio,
        onProgress: (Int) -> Unit,
    ): VideoExportResult {
        require(timelineNodes.isNotEmpty()) { "Timeline must contain at least one clip." }

        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeTitle = title
            .replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
            .trim('_')
            .take(32)
            .ifBlank { "CineCutAI" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "${safeTitle}_${targetResolution.shortTag}_$stamp.mp4"
        val tempOutputFile = File(exportDir, displayName)
        if (tempOutputFile.exists()) tempOutputFile.delete()

        val preferredMime = selectBestVideoMime(targetResolution)
        var actualResolution = targetResolution
        var downgraded = false

        val exportResult = try {
            runTransformerOnMain(
                context = context,
                timelineNodes = timelineNodes,
                musicUri = musicUri,
                resolution = targetResolution,
                aspectRatio = aspectRatio,
                videoMimeType = preferredMime,
                outputFile = tempOutputFile,
                onProgress = onProgress,
            )
        } catch (e: ExportException) {
            if (targetResolution == ExportResolution.UHD_4K) {
                Log.w(TAG, "4K export failed on this device codec (${e.errorCodeName}); retrying 1080p", e)
                if (tempOutputFile.exists()) tempOutputFile.delete()
                actualResolution = ExportResolution.FHD_1080P
                downgraded = true
                runTransformerOnMain(
                    context = context,
                    timelineNodes = timelineNodes,
                    musicUri = musicUri,
                    resolution = ExportResolution.FHD_1080P,
                    aspectRatio = aspectRatio,
                    videoMimeType = MimeTypes.VIDEO_H264,
                    outputFile = tempOutputFile,
                    onProgress = onProgress,
                )
            } else {
                throw e
            }
        }

        val finalDisplayName = if (downgraded) {
            "${safeTitle}_1080p_$stamp.mp4"
        } else {
            displayName
        }

        val savedUri = saveMp4DirectlyToPhoneGallery(
            context = context,
            sourceFile = tempOutputFile,
            displayName = finalDisplayName,
        )

        val (targetW, targetH) = aspectRatio.dimensionsFor(actualResolution)
        val outWidth = if (exportResult.width > 0) exportResult.width else targetW
        val outHeight = if (exportResult.height > 0) exportResult.height else targetH
        val outDuration = if (exportResult.durationMs > 0) {
            exportResult.durationMs
        } else {
            timelineNodes.sumOf { it.durationMs }
        }

        return VideoExportResult(
            contentUri = savedUri,
            displayName = finalDisplayName,
            width = outWidth,
            height = outHeight,
            durationMs = outDuration,
            fileSizeBytes = tempOutputFile.length().coerceAtLeast(exportResult.fileSizeBytes),
            usedResolution = actualResolution,
            downgradedFrom4K = downgraded,
        )
    }

    private fun selectBestVideoMime(resolution: ExportResolution): String {
        if (resolution != ExportResolution.UHD_4K) return MimeTypes.VIDEO_H264
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val hevcSupports4k = codecs.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) } &&
                runCatching {
                    val caps = info.getCapabilitiesForType(MimeTypes.VIDEO_H265).videoCapabilities
                    caps?.isSizeSupported(3840, 2160) == true || caps?.isSizeSupported(2160, 3840) == true
                }.getOrDefault(false)
        }
        return if (hevcSupports4k) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
    }

    private suspend fun runTransformerOnMain(
        context: Context,
        timelineNodes: List<TimelineNode>,
        musicUri: Uri,
        resolution: ExportResolution,
        aspectRatio: EditAspectRatio,
        videoMimeType: String,
        outputFile: File,
        onProgress: (Int) -> Unit,
    ): ExportResult = withContext(Dispatchers.Main) {
        val (targetW, targetH) = aspectRatio.dimensionsFor(resolution)
        val presentation = Presentation.createForWidthAndHeight(
            targetW,
            targetH,
            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
        )
        val sharedEffects = Effects(emptyList(), listOf(presentation))

        val visualItems = timelineNodes.map { node ->
            when (node) {
                is TimelineNode.VideoSegment -> {
                    val mediaItem = MediaItem.Builder()
                        .setUri(node.uri)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(node.startMs)
                                .setEndPositionMs(node.endMs)
                                .build()
                        )
                        .build()
                    EditedMediaItem.Builder(mediaItem)
                        .setRemoveAudio(true)
                        .setEffects(sharedEffects)
                        .build()
                }
                is TimelineNode.PhotoMoment -> {
                    val detectedMime = context.contentResolver.getType(node.uri)
                    val mediaItemBuilder = MediaItem.Builder()
                        .setUri(node.uri)
                        .setImageDurationMs(node.durationMs)
                    if (!detectedMime.isNullOrBlank()) {
                        mediaItemBuilder.setMimeType(detectedMime)
                    }
                    EditedMediaItem.Builder(mediaItemBuilder.build())
                        .setFrameRate(30)
                        .setEffects(sharedEffects)
                        .build()
                }
            }
        }

        val videoSequence = EditedMediaItemSequence.withVideoFrom(visualItems)
        val audioItem = EditedMediaItem.Builder(MediaItem.fromUri(musicUri)).build()
        val audioSequence = EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
            .buildUpon()
            .setIsLooping(true)
            .build()
        val composition = Composition.Builder(videoSequence, audioSequence).build()

        suspendCancellableCoroutine { cont ->
            val handler = Handler(Looper.getMainLooper())
            val progressHolder = ProgressHolder()
            var finished = false
            lateinit var transformer: Transformer

            val pollRunnable = object : Runnable {
                override fun run() {
                    if (finished) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(progressHolder.progress.coerceIn(0, 99))
                    }
                    if (state != Transformer.PROGRESS_STATE_NOT_STARTED && !finished) {
                        handler.postDelayed(this, 350L)
                    }
                }
            }

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished = true
                    handler.removeCallbacks(pollRunnable)
                    onProgress(100)
                    if (cont.isActive) {
                        cont.resume(exportResult)
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    finished = true
                    handler.removeCallbacks(pollRunnable)
                    if (cont.isActive) {
                        cont.resumeWithException(exportException)
                    }
                }
            }

            transformer = Transformer.Builder(context)
                .setVideoMimeType(videoMimeType)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(listener)
                .build()

            cont.invokeOnCancellation {
                finished = true
                handler.removeCallbacks(pollRunnable)
                handler.post {
                    runCatching { transformer.cancel() }
                }
            }

            try {
                transformer.start(composition, outputFile.absolutePath)
                handler.postDelayed(pollRunnable, 350L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finished = true
                handler.removeCallbacks(pollRunnable)
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }
        }
    }

    private suspend fun saveMp4DirectlyToPhoneGallery(
        context: Context,
        sourceFile: File,
        displayName: String,
    ): Uri = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/CineCutAI")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("Unable to create MediaStore video entry on phone.")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input ->
                        input.copyTo(out)
                    }
                } ?: throw IllegalStateException("Unable to write MP4 to phone gallery.")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                uri
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        } else {
            val permDir = File(context.filesDir, "exports").apply { mkdirs() }
            val destFile = File(permDir, displayName)
            sourceFile.copyTo(destFile, overwrite = true)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
        }
    }
}
