package com.example.ui.studio

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.example.data.model.AiEditPlan
import com.example.data.model.DirectorChatMessage
import com.example.data.model.EditAspectRatio
import com.example.data.model.EditProject
import com.example.data.model.EditProjectStatus
import com.example.data.model.ExportResolution
import com.example.data.model.MusicScoreBlueprint
import com.example.data.model.TimelineNode
import com.example.data.repository.AiDirectorRepository
import com.example.data.repository.CoverAspectChoice
import com.example.data.repository.CoverSizeChoice
import com.example.data.repository.EditHistoryRepository
import com.example.media.PromptMusicSynthesizer
import com.example.media.VideoEditComposer
import com.example.media.VideoExportResult
import com.example.media.VideoFrameExtractor
import com.example.media.VideoMetadataInfo
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val TAG = "CineCutVM"

enum class CraftStage(val label: String) {
    IDLE("Ready"),
    INSPECTING_MEDIA("Reading video frames & photo pool..."),
    AI_MATCHING("AI choosing matching photos & crafting cuts..."),
    COMPOSING_MUSIC("Composing custom music from your prompt..."),
    RENDERING_VIDEO("Rendering watermark-free MP4 on device..."),
    SAVING_HISTORY("Saving to your mobile gallery & cloud library..."),
    DONE("Ready on your phone!"),
}

data class StudioUiState(
    val sourceVideoUri: Uri? = null,
    val sourceVideoInfo: VideoMetadataInfo? = null,
    val candidatePhotoUris: List<Uri> = emptyList(),
    val musicPrompt: String = "Upbeat cinematic synthwave with warm bass",
    val customAudioUri: Uri? = null,
    val customAudioName: String? = null,
    val targetResolution: ExportResolution = ExportResolution.UHD_4K,
    val aspectRatio: EditAspectRatio = EditAspectRatio.PORTRAIT_9_16,
    val stage: CraftStage = CraftStage.IDLE,
    val renderProgress: Int = 0,
    val aiPlan: AiEditPlan? = null,
    val timelineNodes: List<TimelineNode> = emptyList(),
    val generatedMusicUri: Uri? = null,
    val isPreviewingMusic: Boolean = false,
    val exportResult: VideoExportResult? = null,
    val errorMessage: String? = null,
    val statusBanner: String? = null,
)

sealed interface HistoryUiState {
    data object Loading : HistoryUiState
    data class Success(val projects: List<EditProject>) : HistoryUiState
    data class Error(val message: String) : HistoryUiState
}

sealed interface CoverGenUiState {
    data object Idle : CoverGenUiState
    data object Loading : CoverGenUiState
    data class Success(val bitmap: Bitmap, val savedUri: Uri? = null) : CoverGenUiState
    data class Error(val message: String) : CoverGenUiState
}

data class DirectorToolsUiState(
    val messages: List<DirectorChatMessage> = listOf(
        DirectorChatMessage(
            id = "welcome",
            isFromUser = false,
            text = "Hi! I'm your CineCut AI Director. Ask me for music prompts, viral YouTube titles, hashtags, or pacing tips for your 4K edits."
        )
    ),
    val isChatLoading: Boolean = false,
    val chatError: String? = null,
    val coverPrompt: String = "Golden hour mountain roadtrip film still, vibrant cinema glow",
    val coverAspect: CoverAspectChoice = CoverAspectChoice.LANDSCAPE_16_9,
    val coverSize: CoverSizeChoice = CoverSizeChoice.SIZE_2K,
    val coverGenState: CoverGenUiState = CoverGenUiState.Idle,
)

class CineCutViewModel(
    private val historyRepository: EditHistoryRepository,
    private val aiRepository: AiDirectorRepository,
    private val currentUserId: String,
) : ViewModel() {

    private val _studioState = MutableStateFlow(StudioUiState())
    val studioState: StateFlow<StudioUiState> = _studioState.asStateFlow()

    private val _directorState = MutableStateFlow(DirectorToolsUiState())
    val directorState: StateFlow<DirectorToolsUiState> = _directorState.asStateFlow()

    val historyState: StateFlow<HistoryUiState> = historyRepository.observeEdits(currentUserId)
        .map<List<EditProject>, HistoryUiState> { HistoryUiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing edit history", rootError)
            emit(HistoryUiState.Error(rootError.localizedMessage ?: "Failed to load saved edits."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = HistoryUiState.Loading,
        )

    private val chatHistory = mutableListOf<Content>()
    private var musicPreviewPlayer: MediaPlayer? = null

    fun onVideoSelected(context: Context, uri: Uri) {
        viewModelScope.launch {
            try {
                val info = VideoFrameExtractor.inspectVideo(context, uri)
                val autoAspect = if (info.width >= info.height) {
                    EditAspectRatio.LANDSCAPE_16_9
                } else {
                    EditAspectRatio.PORTRAIT_9_16
                }
                _studioState.update {
                    it.copy(
                        sourceVideoUri = uri,
                        sourceVideoInfo = info,
                        aspectRatio = autoAspect,
                        exportResult = null,
                        aiPlan = null,
                        errorMessage = null,
                        statusBanner = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to inspect video", e)
                _studioState.update {
                    it.copy(errorMessage = "Could not read selected video: ${e.localizedMessage ?: "Unknown error"}")
                }
            }
        }
    }

    fun onCandidatePhotosSelected(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val capped = (studioState.value.candidatePhotoUris + uris).distinct().take(12)
        _studioState.update {
            it.copy(candidatePhotoUris = capped, errorMessage = null)
        }
    }

    fun removeCandidatePhoto(uri: Uri) {
        _studioState.update {
            it.copy(candidatePhotoUris = it.candidatePhotoUris.filterNot { item -> item == uri })
        }
    }

    fun onMusicPromptChanged(prompt: String) {
        _studioState.update { it.copy(musicPrompt = prompt) }
    }

    fun onCustomAudioSelected(context: Context, uri: Uri) {
        val name = VideoFrameExtractor.resolveDisplayName(context, uri) ?: "Custom Audio"
        _studioState.update {
            it.copy(customAudioUri = uri, customAudioName = name, errorMessage = null)
        }
    }

    fun clearCustomAudio() {
        _studioState.update { it.copy(customAudioUri = null, customAudioName = null) }
    }

    fun onResolutionSelected(resolution: ExportResolution) {
        _studioState.update { it.copy(targetResolution = resolution) }
    }

    fun onAspectRatioSelected(aspectRatio: EditAspectRatio) {
        _studioState.update { it.copy(aspectRatio = aspectRatio) }
    }

    fun dismissBannerOrError() {
        _studioState.update { it.copy(errorMessage = null, statusBanner = null) }
    }

    @OptIn(UnstableApi::class)
    fun runFullAutoCraft(context: Context) {
        val current = _studioState.value
        val videoUri = current.sourceVideoUri ?: run {
            _studioState.update { it.copy(errorMessage = "Please select a video first.") }
            return
        }
        if (current.stage != CraftStage.IDLE && current.stage != CraftStage.DONE) return

        stopMusicPreview()

        viewModelScope.launch {
            try {
                _studioState.update {
                    it.copy(
                        stage = CraftStage.INSPECTING_MEDIA,
                        renderProgress = 0,
                        errorMessage = null,
                        statusBanner = null,
                        exportResult = null,
                    )
                }

                val videoInfo = current.sourceVideoInfo ?: VideoFrameExtractor.inspectVideo(context, videoUri)
                val frames = VideoFrameExtractor.extractSampleFrames(context, videoUri, frameCount = 4, maxDimension = 480)
                val photoUris = current.candidatePhotoUris.take(12)
                val photoBitmaps = photoUris.mapNotNull { photoUri ->
                    VideoFrameExtractor.decodeScaledBitmap(context, photoUri, maxDimension = 440)
                }

                _studioState.update { it.copy(stage = CraftStage.AI_MATCHING) }
                val plan = aiRepository.analyzeAndPlanEdit(
                    videoDurationMs = videoInfo.durationMs,
                    videoWidth = videoInfo.width,
                    videoHeight = videoInfo.height,
                    videoFrames = frames,
                    candidatePhotoUris = photoUris,
                    candidatePhotoBitmaps = photoBitmaps,
                    musicPrompt = current.musicPrompt,
                )

                // Recycle temporary bitmaps once Gemini has consumed them
                frames.forEach { if (!it.isRecycled) it.recycle() }
                photoBitmaps.forEach { if (!it.isRecycled) it.recycle() }

                val timelineNodes = buildInterleavedTimeline(videoUri, plan)
                val totalTimelineMs = timelineNodes.sumOf { it.durationMs }.coerceAtLeast(4_000L)

                _studioState.update {
                    it.copy(
                        stage = CraftStage.COMPOSING_MUSIC,
                        aiPlan = plan,
                        timelineNodes = timelineNodes,
                    )
                }

                val musicUri = if (current.customAudioUri != null) {
                    current.customAudioUri
                } else {
                    val wavFile = PromptMusicSynthesizer.synthesizeToWavFile(
                        context = context,
                        blueprint = plan.musicBlueprint,
                        durationMs = totalTimelineMs + 1_500L,
                    )
                    Uri.fromFile(wavFile)
                }

                _studioState.update {
                    it.copy(
                        stage = CraftStage.RENDERING_VIDEO,
                        generatedMusicUri = musicUri,
                        renderProgress = 5,
                    )
                }

                val exportResult = VideoEditComposer.composeAndExportToPhone(
                    context = context,
                    title = plan.title,
                    timelineNodes = timelineNodes,
                    musicUri = musicUri,
                    targetResolution = current.targetResolution,
                    aspectRatio = current.aspectRatio,
                    onProgress = { pct ->
                        _studioState.update { st -> st.copy(renderProgress = pct) }
                    },
                )

                _studioState.update { it.copy(stage = CraftStage.SAVING_HISTORY) }

                val project = EditProject(
                    userId = currentUserId,
                    title = plan.title,
                    vibeSummary = plan.vibeSummary,
                    musicPrompt = current.musicPrompt.ifBlank { plan.musicBlueprint.genre },
                    musicBlueprintSummary = plan.musicBlueprint.summary,
                    targetResolution = exportResult.usedResolution.name,
                    aspectRatio = current.aspectRatio.name,
                    totalDurationSec = (exportResult.durationMs / 1000L).coerceAtLeast(1L),
                    selectedPhotoCount = plan.matchedPhotos.size.toLong(),
                    bpm = plan.musicBlueprint.bpm.toLong(),
                    watermarkFree = true,
                    exportedFileUri = exportResult.contentUri.toString(),
                    exportedDisplayName = exportResult.displayName,
                    status = EditProjectStatus.COMPLETED.name,
                )

                val saveResult = historyRepository.saveCompletedEdit(project)
                val statusMsg = buildString {
                    append("Saved watermark-free ${exportResult.usedResolution.shortTag} MP4 directly to Movies/CineCutAI.")
                    if (exportResult.downgradedFrom4K) {
                        append(" (Device hardware codec capped 4K, encoded at 1080p.)")
                    }
                    if (saveResult.isFailure) {
                        append(" Cloud sync skipped: ${saveResult.exceptionOrNull()?.localizedMessage}")
                    }
                }

                _studioState.update {
                    it.copy(
                        stage = CraftStage.DONE,
                        renderProgress = 100,
                        exportResult = exportResult,
                        statusBanner = statusMsg,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Auto-craft pipeline failed", e)
                _studioState.update {
                    it.copy(
                        stage = CraftStage.IDLE,
                        renderProgress = 0,
                        errorMessage = e.localizedMessage ?: "Failed to create automated edit.",
                    )
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    fun regenerateMusicAndReexport(context: Context) {
        val current = _studioState.value
        val plan = current.aiPlan ?: return
        if (current.timelineNodes.isEmpty()) return
        if (current.stage != CraftStage.IDLE && current.stage != CraftStage.DONE) return

        stopMusicPreview()

        viewModelScope.launch {
            try {
                _studioState.update {
                    it.copy(
                        stage = CraftStage.COMPOSING_MUSIC,
                        renderProgress = 0,
                        errorMessage = null,
                    )
                }

                val newBlueprint: MusicScoreBlueprint = aiRepository.composeMusicBlueprintFromPrompt(
                    current.musicPrompt.ifBlank { "Cinematic upbeat electronic edit soundtrack" }
                )
                val updatedPlan = plan.copy(musicBlueprint = newBlueprint)
                val totalMs = current.timelineNodes.sumOf { it.durationMs }.coerceAtLeast(4_000L)
                val wavFile = PromptMusicSynthesizer.synthesizeToWavFile(
                    context = context,
                    blueprint = newBlueprint,
                    durationMs = totalMs + 1_500L,
                )
                val musicUri = Uri.fromFile(wavFile)

                _studioState.update {
                    it.copy(
                        stage = CraftStage.RENDERING_VIDEO,
                        aiPlan = updatedPlan,
                        generatedMusicUri = musicUri,
                        renderProgress = 10,
                    )
                }

                val exportResult = VideoEditComposer.composeAndExportToPhone(
                    context = context,
                    title = updatedPlan.title,
                    timelineNodes = current.timelineNodes,
                    musicUri = musicUri,
                    targetResolution = current.targetResolution,
                    aspectRatio = current.aspectRatio,
                    onProgress = { pct ->
                        _studioState.update { st -> st.copy(renderProgress = pct) }
                    },
                )

                val project = EditProject(
                    userId = currentUserId,
                    title = "${updatedPlan.title} (Remix)",
                    vibeSummary = updatedPlan.vibeSummary,
                    musicPrompt = current.musicPrompt,
                    musicBlueprintSummary = newBlueprint.summary,
                    targetResolution = exportResult.usedResolution.name,
                    aspectRatio = current.aspectRatio.name,
                    totalDurationSec = (exportResult.durationMs / 1000L).coerceAtLeast(1L),
                    selectedPhotoCount = updatedPlan.matchedPhotos.size.toLong(),
                    bpm = newBlueprint.bpm.toLong(),
                    watermarkFree = true,
                    exportedFileUri = exportResult.contentUri.toString(),
                    exportedDisplayName = exportResult.displayName,
                    status = EditProjectStatus.COMPLETED.name,
                )
                historyRepository.saveCompletedEdit(project)

                _studioState.update {
                    it.copy(
                        stage = CraftStage.DONE,
                        renderProgress = 100,
                        exportResult = exportResult,
                        statusBanner = "Re-exported ${exportResult.usedResolution.shortTag} edit with updated prompt music!",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Remix export failed", e)
                _studioState.update {
                    it.copy(
                        stage = CraftStage.DONE,
                        errorMessage = e.localizedMessage ?: "Failed to regenerate music & video.",
                    )
                }
            }
        }
    }

    fun toggleMusicPreview(context: Context) {
        val uri = _studioState.value.generatedMusicUri ?: return
        if (_studioState.value.isPreviewingMusic) {
            stopMusicPreview()
            return
        }
        try {
            musicPreviewPlayer?.release()
            musicPreviewPlayer = MediaPlayer().apply {
                setDataSource(context, uri)
                setOnCompletionListener {
                    _studioState.update { it.copy(isPreviewingMusic = false) }
                }
                prepare()
                start()
            }
            _studioState.update { it.copy(isPreviewingMusic = true) }
        } catch (e: Exception) {
            Log.e(TAG, "Audio preview failed", e)
            _studioState.update {
                it.copy(isPreviewingMusic = false, errorMessage = "Unable to preview audio track.")
            }
        }
    }

    private fun stopMusicPreview() {
        runCatching {
            musicPreviewPlayer?.stop()
            musicPreviewPlayer?.release()
        }
        musicPreviewPlayer = null
        _studioState.update { it.copy(isPreviewingMusic = false) }
    }

    private fun buildInterleavedTimeline(videoUri: Uri, plan: AiEditPlan): List<TimelineNode> {
        val nodes = mutableListOf<TimelineNode>()
        val videoSegs = plan.videoWindows
        val photos = plan.matchedPhotos
        val maxLoops = maxOf(videoSegs.size, photos.size)
        for (i in 0 until maxLoops) {
            if (i < videoSegs.size) {
                val seg = videoSegs[i]
                nodes.add(
                    TimelineNode.VideoSegment(
                        uri = videoUri,
                        startMs = seg.startMs,
                        endMs = seg.endMs,
                        label = seg.reason,
                    )
                )
            }
            if (i < photos.size) {
                val photo = photos[i]
                nodes.add(
                    TimelineNode.PhotoMoment(
                        uri = photo.uri,
                        durationMs = photo.displayDurationMs,
                        label = photo.reason,
                        similarityScore = photo.similarityScore,
                    )
                )
            }
        }
        return nodes
    }

    fun renameSavedEdit(editId: String, newTitle: String) {
        viewModelScope.launch {
            historyRepository.renameEdit(editId, newTitle)
                .onFailure { err ->
                    _studioState.update { it.copy(errorMessage = err.localizedMessage ?: "Rename failed") }
                }
        }
    }

    fun deleteSavedEdit(editId: String) {
        viewModelScope.launch {
            historyRepository.deleteEdit(editId)
                .onFailure { err ->
                    _studioState.update { it.copy(errorMessage = err.localizedMessage ?: "Delete failed") }
                }
        }
    }

    // --- AI Director Chat & Thumbnail Studio ---

    fun sendDirectorChat(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || _directorState.value.isChatLoading) return

        val userMsg = DirectorChatMessage(
            id = UUID.randomUUID().toString(),
            isFromUser = true,
            text = trimmed,
        )
        val pendingBotId = UUID.randomUUID().toString()

        _directorState.update {
            it.copy(
                messages = it.messages + userMsg + DirectorChatMessage(pendingBotId, false, "Thinking..."),
                isChatLoading = true,
                chatError = null,
            )
        }

        viewModelScope.launch {
            try {
                val replyBuffer = StringBuilder()
                aiRepository.sendChatMessageStream(chatHistory.toList(), trimmed).collect { text ->
                    replyBuffer.clear()
                    replyBuffer.append(text)
                }
                val finalReply = replyBuffer.toString().ifBlank { "No response received." }
                chatHistory.add(content("user") { text(trimmed) })
                chatHistory.add(content("model") { text(finalReply) })

                _directorState.update { state ->
                    state.copy(
                        messages = state.messages.map {
                            if (it.id == pendingBotId) it.copy(text = finalReply) else it
                        },
                        isChatLoading = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Director chat error", e)
                _directorState.update { state ->
                    state.copy(
                        messages = state.messages.filterNot { it.id == pendingBotId },
                        isChatLoading = false,
                        chatError = e.localizedMessage ?: "AI Director chat failed.",
                    )
                }
            }
        }
    }

    fun onCoverPromptChanged(prompt: String) {
        _directorState.update { it.copy(coverPrompt = prompt) }
    }

    fun onCoverAspectSelected(aspect: CoverAspectChoice) {
        _directorState.update { it.copy(coverAspect = aspect) }
    }

    fun onCoverSizeSelected(size: CoverSizeChoice) {
        _directorState.update { it.copy(coverSize = size) }
    }

    fun generateCoverImage() {
        val current = _directorState.value
        val prompt = current.coverPrompt.trim()
        if (prompt.isEmpty()) return

        viewModelScope.launch {
            _directorState.update { it.copy(coverGenState = CoverGenUiState.Loading) }
            try {
                val bitmap = aiRepository.generateThumbnailCover(
                    promptText = prompt,
                    aspectChoice = current.coverAspect,
                    sizeChoice = current.coverSize,
                )
                _directorState.update {
                    it.copy(coverGenState = CoverGenUiState.Success(bitmap = bitmap))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Cover image generation failed", e)
                _directorState.update {
                    it.copy(
                        coverGenState = CoverGenUiState.Error(
                            e.localizedMessage ?: "Failed to generate cover image."
                        )
                    )
                }
            }
        }
    }

    fun saveCoverToGallery(context: Context) {
        val success = _directorState.value.coverGenState as? CoverGenUiState.Success ?: return
        viewModelScope.launch {
            try {
                val uri = withContext(Dispatchers.IO) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, "CineCutCover_${System.currentTimeMillis()}.png")
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/CineCutAI")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val resolver = context.contentResolver
                        val inserted = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            ?: throw IllegalStateException("Failed to create gallery entry.")
                        resolver.openOutputStream(inserted)?.use { out ->
                            success.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        resolver.update(inserted, values, null, null)
                        inserted
                    } else {
                        val dir = File(context.filesDir, "exports").apply { mkdirs() }
                        val file = File(dir, "CineCutCover_${System.currentTimeMillis()}.png")
                        file.outputStream().use { out ->
                            success.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    }
                }
                _directorState.update {
                    it.copy(coverGenState = success.copy(savedUri = uri))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Save cover failed", e)
                _directorState.update {
                    it.copy(coverGenState = CoverGenUiState.Error(e.localizedMessage ?: "Failed to save cover."))
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopMusicPreview()
    }
}
