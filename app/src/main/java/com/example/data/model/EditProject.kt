package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class ExportResolution(val label: String, val shortTag: String, val shortSide: Int, val longSide: Int) {
    UHD_4K("4K Ultra HD (2160p)", "4K UHD", 2160, 3840),
    FHD_1080P("Full HD (1080p)", "1080p", 1080, 1920);

    companion object {
        fun fromRaw(raw: String?): ExportResolution =
            entries.firstOrNull { it.name == raw } ?: UHD_4K
    }
}

enum class EditAspectRatio(val label: String, val ratioText: String) {
    PORTRAIT_9_16("Reels / Shorts (9:16)", "9:16"),
    LANDSCAPE_16_9("YouTube Widescreen (16:9)", "16:9"),
    SQUARE_1_1("Instagram Square (1:1)", "1:1");

    fun dimensionsFor(resolution: ExportResolution): Pair<Int, Int> = when (this) {
        PORTRAIT_9_16 -> resolution.shortSide to resolution.longSide
        LANDSCAPE_16_9 -> resolution.longSide to resolution.shortSide
        SQUARE_1_1 -> resolution.shortSide to resolution.shortSide
    }

    companion object {
        fun fromRaw(raw: String?): EditAspectRatio =
            entries.firstOrNull { it.name == raw } ?: PORTRAIT_9_16
    }
}

enum class EditProjectStatus {
    DRAFT,
    COMPLETED;

    companion object {
        fun fromRaw(raw: String?): EditProjectStatus =
            entries.firstOrNull { it.name == raw } ?: COMPLETED
    }
}

@Keep
@IgnoreExtraProperties
data class EditProject(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val vibeSummary: String = "",
    val musicPrompt: String = "",
    val musicBlueprintSummary: String = "",
    val targetResolution: String = ExportResolution.UHD_4K.name,
    val aspectRatio: String = EditAspectRatio.PORTRAIT_9_16.name,
    val totalDurationSec: Long = 0L,
    val selectedPhotoCount: Long = 0L,
    val bpm: Long = 120L,
    val watermarkFree: Boolean = true,
    val exportedFileUri: String = "",
    val exportedDisplayName: String = "",
    val status: String = EditProjectStatus.COMPLETED.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "title" to title.take(120).ifBlank { "CineCut AI Edit" },
        "vibeSummary" to vibeSummary.take(500),
        "musicPrompt" to musicPrompt.take(300),
        "musicBlueprintSummary" to musicBlueprintSummary.take(300),
        "targetResolution" to ExportResolution.fromRaw(targetResolution).name,
        "aspectRatio" to EditAspectRatio.fromRaw(aspectRatio).name,
        "totalDurationSec" to totalDurationSec.coerceIn(0L, 600L),
        "selectedPhotoCount" to selectedPhotoCount.coerceIn(0L, 50L),
        "bpm" to bpm.coerceIn(40L, 220L),
        "watermarkFree" to true,
        "exportedFileUri" to exportedFileUri.take(600),
        "exportedDisplayName" to exportedDisplayName.take(200),
        "status" to EditProjectStatus.fromRaw(status).name,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
    )
}
