package com.example.data.model

import android.net.Uri

data class VideoClipWindow(
    val startMs: Long,
    val endMs: Long,
    val reason: String,
)

data class MatchedPhotoChoice(
    val index: Int,
    val uri: Uri,
    val similarityScore: Int,
    val reason: String,
    val displayDurationMs: Long,
)

data class MusicScoreBlueprint(
    val summary: String,
    val genre: String,
    val bpm: Int,
    val rootMidiNote: Int,
    val scaleMode: String,
    val synthStyle: String,
    val drumEnergy: String,
    val chordOffsets: List<Int>,
    val melodyDegrees: List<Int>,
)

data class AiEditPlan(
    val title: String,
    val vibeSummary: String,
    val pacingStyle: String,
    val suggestedAspectRatio: EditAspectRatio,
    val videoWindows: List<VideoClipWindow>,
    val matchedPhotos: List<MatchedPhotoChoice>,
    val musicBlueprint: MusicScoreBlueprint,
    val youtubeTags: List<String>,
)

sealed interface TimelineNode {
    val durationMs: Long
    val label: String

    data class VideoSegment(
        val uri: Uri,
        val startMs: Long,
        val endMs: Long,
        override val label: String,
    ) : TimelineNode {
        override val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1000L)
    }

    data class PhotoMoment(
        val uri: Uri,
        override val durationMs: Long,
        override val label: String,
        val similarityScore: Int,
    ) : TimelineNode
}

data class DirectorChatMessage(
    val id: String,
    val isFromUser: Boolean,
    val text: String,
)
