package com.example.data.repository

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import com.example.data.model.AiEditPlan
import com.example.data.model.EditAspectRatio
import com.example.data.model.MatchedPhotoChoice
import com.example.data.model.MusicScoreBlueprint
import com.example.data.model.VideoClipWindow
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AspectRatio
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ImageConfig
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ImageSize
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "AiDirectorRepo"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val IMAGE_TIMEOUT_MS = 60_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

enum class CoverAspectChoice(val label: String, val sdkAspectRatio: AspectRatio) {
    LANDSCAPE_16_9("16:9 YouTube", AspectRatio.LANDSCAPE_16x9),
    PORTRAIT_9_16("9:16 Shorts", AspectRatio.PORTRAIT_9x16),
    SQUARE_1_1("1:1 Square", AspectRatio.SQUARE_1x1),
    CLASSIC_4_3("4:3 Classic", AspectRatio.LANDSCAPE_4x3),
    PORTRAIT_3_4("3:4 Poster", AspectRatio.PORTRAIT_3x4),
}

enum class CoverSizeChoice(val label: String, val sdkImageSize: ImageSize) {
    SIZE_1K("1K", ImageSize.SIZE_1K),
    SIZE_2K("2K", ImageSize.SIZE_2K),
    SIZE_4K("4K", ImageSize.SIZE_4K),
}

class AiDirectorRepository {

    private val editPlanSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Catchy 2-5 word title for the video edit"),
            "vibeSummary" to Schema.string(description = "1-2 sentence summary of the visual story and why these photos match the video"),
            "pacingStyle" to Schema.enumeration(
                values = listOf("DYNAMIC_BEAT", "CINEMATIC_FLOW", "ENERGETIC_CUTS"),
                description = "Cut pacing style"
            ),
            "suggestedAspectRatio" to Schema.enumeration(
                values = listOf("PORTRAIT_9_16", "LANDSCAPE_16_9", "SQUARE_1_1"),
                description = "Best social export aspect ratio"
            ),
            "videoSegments" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "startMs" to Schema.integer(description = "Segment start timestamp in milliseconds"),
                        "endMs" to Schema.integer(description = "Segment end timestamp in milliseconds"),
                        "reason" to Schema.string(description = "Why this video moment was picked")
                    )
                ),
                description = "2 to 4 highlight video clip windows within the source video duration"
            ),
            "selectedPhotos" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "index" to Schema.integer(description = "0-based index of the matching candidate photo"),
                        "similarityScore" to Schema.integer(description = "Visual similarity and aesthetic match score from 60 to 100"),
                        "reason" to Schema.string(description = "Why this photo matches the video lighting, subject, or vibe"),
                        "displayDurationMs" to Schema.integer(description = "Display duration in milliseconds (1500 to 3500)")
                    )
                ),
                description = "Automatically chosen subset of visually similar/matching candidate photos"
            ),
            "musicBlueprint" to musicBlueprintSchema(),
            "youtubeTags" to Schema.array(
                items = Schema.string(),
                description = "4 to 6 short YouTube/social hashtags without # prefix"
            )
        )
    )

    private fun musicBlueprintSchema() = Schema.obj(
        properties = mapOf(
            "summary" to Schema.string(description = "Short musical description e.g. '118 BPM • Warm Synthwave Drive'"),
            "genre" to Schema.string(description = "Music genre name"),
            "bpm" to Schema.integer(description = "Tempo in BPM between 65 and 165"),
            "rootMidiNote" to Schema.integer(description = "Root MIDI note between 48 and 67"),
            "scaleMode" to Schema.enumeration(
                values = listOf("MAJOR", "MINOR", "PENTATONIC", "SYNTHWAVE_DORIAN"),
                description = "Musical scale mode"
            ),
            "synthStyle" to Schema.enumeration(
                values = listOf("WARM_ANALOG", "CINEMATIC_STRINGS", "LOFI_KEYS", "ELECTRO_PULSE"),
                description = "Lead and pad timbre style"
            ),
            "drumEnergy" to Schema.enumeration(
                values = listOf("CHILL", "GROOVE", "DRIVING"),
                description = "Percussion intensity"
            ),
            "chordOffsets" to Schema.array(
                items = Schema.integer(),
                description = "4 semitone chord root offsets e.g. [0, 5, 7, 3]"
            ),
            "melodyDegrees" to Schema.array(
                items = Schema.integer(),
                description = "8 scale degree indices from 0 to 7"
            )
        )
    )

    private fun planConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = editPlanSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun musicOnlyConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = musicBlueprintSchema()
        maxOutputTokens = 2048
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun chatConfig(level: ThinkingLevel) = generationConfig {
        maxOutputTokens = 2048
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryPlanModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = planConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackPlanModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = planConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val primaryMusicModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = musicOnlyConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackMusicModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = musicOnlyConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val chatSystemInstruction = content {
        text(
            "You are CineCut AI Director, an expert mobile video editor and music producer. " +
                "Help users craft viral 4K watermark-free YouTube Shorts, Reels, and widescreen videos, " +
                "suggest matching photo themes, music prompts, titles, and YouTube SEO tags concisely."
        )
    }

    private val primaryChatModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = chatConfig(ThinkingLevel.LOW),
            systemInstruction = chatSystemInstruction
        )
    }

    private val fallbackChatModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = chatConfig(ThinkingLevel.MINIMAL),
            systemInstruction = chatSystemInstruction
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun analyzeAndPlanEdit(
        videoDurationMs: Long,
        videoWidth: Int,
        videoHeight: Int,
        videoFrames: List<Bitmap>,
        candidatePhotoUris: List<Uri>,
        candidatePhotoBitmaps: List<Bitmap>,
        musicPrompt: String,
    ): AiEditPlan {
        val orientationHint = if (videoWidth >= videoHeight) "LANDSCAPE_16_9" else "PORTRAIT_9_16"
        val effectiveMusicPrompt = musicPrompt.trim().ifBlank {
            "Auto-match the mood, tempo, and visual energy of the video"
        }

        val promptContent = content {
            text(
                "You are an automated AI video & photo editor. Analyze the keyframes from the user's normal video " +
                    "(duration=${videoDurationMs}ms, dimensions=${videoWidth}x${videoHeight}, defaultRatio=$orientationHint) " +
                    "and compare them against the ${candidatePhotoBitmaps.size} candidate photos.\n" +
                    "1) Automatically select the best visually similar/complementary photos (up to 6, or 0 if none provided) " +
                    "by matching color palette, lighting, subject, and energy.\n" +
                    "2) Pick 2-3 highlight videoSegments inside 0..${videoDurationMs}ms (each at least 1500ms long).\n" +
                    "3) Design a musical score blueprint matching this music prompt: \"$effectiveMusicPrompt\".\n"
            )
            videoFrames.forEachIndexed { idx, frame ->
                text("Video Keyframe #$idx:")
                image(frame)
            }
            candidatePhotoBitmaps.forEachIndexed { idx, photo ->
                text("Candidate Photo index=$idx:")
                image(photo)
            }
        }

        val jsonText = runWithFallback(primaryPlanModel, fallbackPlanModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(promptContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }

        if (jsonText.isBlank()) {
            throw IllegalStateException("AI returned an empty edit plan.")
        }

        return parseEditPlanJson(
            jsonText = jsonText,
            videoDurationMs = videoDurationMs,
            candidatePhotoUris = candidatePhotoUris,
            fallbackOrientation = orientationHint,
        )
    }

    suspend fun composeMusicBlueprintFromPrompt(musicPrompt: String): MusicScoreBlueprint {
        val prompt = "Compose a musical score blueprint for a video soundtrack matching: \"${musicPrompt.trim()}\"."
        val jsonText = runWithFallback(primaryMusicModel, fallbackMusicModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                }
            }
            buffer.toString()
        }
        if (jsonText.isBlank()) {
            throw IllegalStateException("AI returned an empty music blueprint.")
        }
        return parseMusicBlueprint(JSONObject(jsonText))
    }

    fun sendChatMessageStream(
        history: List<Content>,
        userMessage: String,
    ): Flow<String> = flow {
        val accumulated = StringBuilder()
        val reply = runWithFallback(primaryChatModel, fallbackChatModel) { model ->
            val chat = model.startChat(history = history)
            val localBuf = StringBuilder()
            chat.sendMessageStream(userMessage).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    localBuf.append(delta)
                }
            }
            localBuf.toString()
        }
        accumulated.append(reply)
        emit(accumulated.toString())
    }

    suspend fun generateThumbnailCover(
        promptText: String,
        aspectChoice: CoverAspectChoice,
        sizeChoice: CoverSizeChoice,
    ): Bitmap {
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.IMAGE)
            imageConfig = ImageConfig.builder()
                .setAspectRatio(aspectChoice.sdkAspectRatio)
                .setImageSize(sizeChoice.sdkImageSize)
                .build()
        }
        val imageModel = Firebase.ai.generativeModel(
            modelName = "gemini-nano-banana-2.1",
            generationConfig = config
        )
        val response = withTimeout(IMAGE_TIMEOUT_MS) {
            imageModel.generateContent(
                "Create a bold, clean, cinematic YouTube thumbnail cover image with no watermark and no text clutter: $promptText"
            )
        }
        val imagePart = response.candidates.firstOrNull()
            ?.content?.parts?.filterIsInstance<ImagePart>()
            ?.firstOrNull()
        return imagePart?.image
            ?: throw IllegalStateException("No cover image was returned by Gemini.")
    }

    private fun parseEditPlanJson(
        jsonText: String,
        videoDurationMs: Long,
        candidatePhotoUris: List<Uri>,
        fallbackOrientation: String,
    ): AiEditPlan {
        val root = JSONObject(jsonText)
        val title = root.optString("title", "CineCut AI Edit").ifBlank { "CineCut AI Edit" }
        val vibeSummary = root.optString("vibeSummary", "Automated rhythm cut with matched moments.")
        val pacingStyle = root.optString("pacingStyle", "DYNAMIC_BEAT")
        val suggestedRatio = EditAspectRatio.fromRaw(
            root.optString("suggestedAspectRatio", fallbackOrientation)
        )

        val safeDuration = videoDurationMs.coerceAtLeast(3_000L)
        val segmentsArr = root.optJSONArray("videoSegments")
        val parsedSegments = mutableListOf<VideoClipWindow>()
        if (segmentsArr != null) {
            for (i in 0 until segmentsArr.length()) {
                val obj = segmentsArr.optJSONObject(i) ?: continue
                val rawStart = obj.optLong("startMs", 0L).coerceIn(0L, safeDuration - 1000L)
                val rawEnd = obj.optLong("endMs", (rawStart + 3500L).coerceAtMost(safeDuration))
                    .coerceIn(rawStart + 1000L, safeDuration)
                val reason = obj.optString("reason", "Highlight moment")
                parsedSegments.add(VideoClipWindow(rawStart, rawEnd, reason))
            }
        }
        if (parsedSegments.isEmpty()) {
            val mid = safeDuration / 2L
            parsedSegments.add(VideoClipWindow(0L, minOf(safeDuration, 4500L), "Opening action"))
            if (safeDuration > 6000L) {
                parsedSegments.add(
                    VideoClipWindow(
                        (mid - 1500L).coerceAtLeast(0L),
                        (mid + 2500L).coerceAtMost(safeDuration),
                        "Peak highlight"
                    )
                )
            }
        }

        val photosArr = root.optJSONArray("selectedPhotos")
        val matchedPhotos = mutableListOf<MatchedPhotoChoice>()
        val usedIndices = mutableSetOf<Int>()
        if (photosArr != null && candidatePhotoUris.isNotEmpty()) {
            for (i in 0 until photosArr.length()) {
                val obj = photosArr.optJSONObject(i) ?: continue
                val idx = obj.optInt("index", -1)
                if (idx in candidatePhotoUris.indices && usedIndices.add(idx)) {
                    val score = obj.optInt("similarityScore", 88).coerceIn(50, 100)
                    val reason = obj.optString("reason", "Visual color & mood match")
                    val durMs = obj.optLong("displayDurationMs", 2200L).coerceIn(1400L, 4000L)
                    matchedPhotos.add(
                        MatchedPhotoChoice(
                            index = idx,
                            uri = candidatePhotoUris[idx],
                            similarityScore = score,
                            reason = reason,
                            displayDurationMs = durMs,
                        )
                    )
                }
            }
        }

        val musicObj = root.optJSONObject("musicBlueprint")
        val musicBlueprint = if (musicObj != null) {
            parseMusicBlueprint(musicObj)
        } else {
            MusicScoreBlueprint(
                summary = "120 BPM • Cinematic Electronic Pulse",
                genre = "Cinematic Synth",
                bpm = 120,
                rootMidiNote = 57,
                scaleMode = "SYNTHWAVE_DORIAN",
                synthStyle = "WARM_ANALOG",
                drumEnergy = "GROOVE",
                chordOffsets = listOf(0, 5, 7, 3),
                melodyDegrees = listOf(0, 2, 4, 2, 5, 4, 2, 1),
            )
        }

        val tagsArr = root.optJSONArray("youtubeTags")
        val tags = mutableListOf<String>()
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val tag = tagsArr.optString(i).trim().removePrefix("#")
                if (tag.isNotBlank()) tags.add(tag)
            }
        }
        if (tags.isEmpty()) {
            tags.addAll(listOf("CineCutAI", "4KEdit", "AIVideo", "Shorts"))
        }

        return AiEditPlan(
            title = title,
            vibeSummary = vibeSummary,
            pacingStyle = pacingStyle,
            suggestedAspectRatio = suggestedRatio,
            videoWindows = parsedSegments,
            matchedPhotos = matchedPhotos,
            musicBlueprint = musicBlueprint,
            youtubeTags = tags,
        )
    }

    private fun parseMusicBlueprint(obj: JSONObject): MusicScoreBlueprint {
        val chordsArr = obj.optJSONArray("chordOffsets")
        val chords = mutableListOf<Int>()
        if (chordsArr != null) {
            for (i in 0 until chordsArr.length()) {
                chords.add(chordsArr.optInt(i, 0).coerceIn(-12, 12))
            }
        }
        val melodyArr = obj.optJSONArray("melodyDegrees")
        val melody = mutableListOf<Int>()
        if (melodyArr != null) {
            for (i in 0 until melodyArr.length()) {
                melody.add(melodyArr.optInt(i, 0).coerceIn(0, 10))
            }
        }
        return MusicScoreBlueprint(
            summary = obj.optString("summary", "118 BPM • Prompt-Synced Score"),
            genre = obj.optString("genre", "Cinematic"),
            bpm = obj.optInt("bpm", 118).coerceIn(65, 165),
            rootMidiNote = obj.optInt("rootMidiNote", 57).coerceIn(48, 67),
            scaleMode = obj.optString("scaleMode", "MINOR"),
            synthStyle = obj.optString("synthStyle", "WARM_ANALOG"),
            drumEnergy = obj.optString("drumEnergy", "GROOVE"),
            chordOffsets = chords.ifEmpty { listOf(0, 5, 7, 3) },
            melodyDegrees = melody.ifEmpty { listOf(0, 2, 4, 2, 5, 4, 2, 1) },
        )
    }
}
