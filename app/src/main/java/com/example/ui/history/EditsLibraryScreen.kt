package com.example.ui.history

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.EditAspectRatio
import com.example.data.model.EditProject
import com.example.data.model.ExportResolution
import com.example.media.MediaShareHelper
import com.example.ui.components.VideoPlayerBox
import com.example.ui.studio.HistoryUiState

@Composable
fun EditsLibraryScreen(
    historyState: HistoryUiState,
    onRenameEdit: (String, String) -> Unit,
    onDeleteEdit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var previewProject by remember { mutableStateOf<EditProject?>(null) }
    var renameProject by remember { mutableStateOf<EditProject?>(null) }
    var renameText by remember { mutableStateOf("") }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = "My 4K Exports",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "Saved directly to Movies/CineCutAI on your phone & synced to your account",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(14.dp))

            when (historyState) {
                is HistoryUiState.Loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                is HistoryUiState.Error -> {
                    Surface(
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = historyState.message,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                is HistoryUiState.Success -> {
                    if (historyState.projects.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(24.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MovieCreation,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(56.dp),
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = "No exports yet",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Pick a video in Auto Studio to generate your first watermark-free 4K edit.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(historyState.projects, key = { it.id }) { project ->
                                ExportedEditCard(
                                    project = project,
                                    onPlayInline = { previewProject = project },
                                    onOpenOnPhone = {
                                        if (project.exportedFileUri.isNotBlank()) {
                                            MediaShareHelper.openVideoDirectlyOnPhone(
                                                context,
                                                Uri.parse(project.exportedFileUri),
                                            )
                                        }
                                    },
                                    onShareYouTube = {
                                        if (project.exportedFileUri.isNotBlank()) {
                                            MediaShareHelper.shareToYouTube(
                                                context = context,
                                                videoUri = Uri.parse(project.exportedFileUri),
                                                title = project.title,
                                                tags = listOf("CineCutAI", "4KEdit"),
                                            )
                                        }
                                    },
                                    onShareSocials = {
                                        if (project.exportedFileUri.isNotBlank()) {
                                            MediaShareHelper.shareToAllSocialApps(
                                                context = context,
                                                videoUri = Uri.parse(project.exportedFileUri),
                                                title = project.title,
                                                tags = listOf("CineCutAI", "4KEdit"),
                                            )
                                        }
                                    },
                                    onRenameClicked = {
                                        renameProject = project
                                        renameText = project.title
                                    },
                                    onDeleteClicked = { onDeleteEdit(project.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    previewProject?.let { proj ->
        val ratioEnum = EditAspectRatio.fromRaw(proj.aspectRatio)
        val ratioFloat = when (ratioEnum) {
            EditAspectRatio.PORTRAIT_9_16 -> 9f / 16f
            EditAspectRatio.LANDSCAPE_16_9 -> 16f / 9f
            EditAspectRatio.SQUARE_1_1 -> 1f
        }
        AlertDialog(
            onDismissRequest = { previewProject = null },
            title = { Text(proj.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                if (proj.exportedFileUri.isNotBlank()) {
                    VideoPlayerBox(
                        videoUri = Uri.parse(proj.exportedFileUri),
                        aspectRatio = ratioFloat,
                        autoPlay = true,
                    )
                } else {
                    Text("Local video URI unavailable on this device.")
                }
            },
            confirmButton = {
                TextButton(onClick = { previewProject = null }) {
                    Text("Close")
                }
            },
        )
    }

    renameProject?.let { proj ->
        AlertDialog(
            onDismissRequest = { renameProject = null },
            title = { Text("Rename Export") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Edit title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (renameText.isNotBlank()) {
                            onRenameEdit(proj.id, renameText)
                        }
                        renameProject = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameProject = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ExportedEditCard(
    project: EditProject,
    onPlayInline: () -> Unit,
    onOpenOnPhone: () -> Unit,
    onShareYouTube: () -> Unit,
    onShareSocials: () -> Unit,
    onRenameClicked: () -> Unit,
    onDeleteClicked: () -> Unit,
) {
    val res = ExportResolution.fromRaw(project.targetResolution)
    val ratio = EditAspectRatio.fromRaw(project.aspectRatio)
    val hasLocalFile = project.exportedFileUri.isNotBlank()

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(20.dp))
            .testTag("export_card_${project.id}"),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = project.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${res.shortTag} • ${ratio.ratioText} • ${project.totalDurationSec}s • ${project.selectedPhotoCount} photos • No Watermark",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                Row {
                    IconButton(onClick = onRenameClicked) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Rename edit",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onDeleteClicked) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete edit",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (project.vibeSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = project.vibeSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (project.musicBlueprintSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Music: ${project.musicBlueprintSummary}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (hasLocalFile) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onPlayInline,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.PlayCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Play", maxLines = 1)
                    }
                    Button(
                        onClick = onOpenOnPhone,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Open", maxLines = 1)
                    }
                    Button(
                        onClick = onShareYouTube,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondary,
                            contentColor = MaterialTheme.colorScheme.onSecondary,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Icon(Icons.Rounded.SmartDisplay, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("YouTube", maxLines = 1)
                    }
                    IconButton(onClick = onShareSocials) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "Share to other social apps",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}
