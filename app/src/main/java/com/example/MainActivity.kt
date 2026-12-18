package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.repository.AiDirectorRepository
import com.example.data.repository.EditHistoryRepository
import com.example.security.configureAppCheck
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.signOut
import com.example.ui.director.AiDirectorScreen
import com.example.ui.history.EditsLibraryScreen
import com.example.ui.studio.CineCutViewModel
import com.example.ui.studio.StudioScreen
import com.example.ui.theme.CineCutTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

enum class StudioTab(val label: String, val icon: ImageVector) {
    AUTO_STUDIO("Auto Studio", Icons.Rounded.AutoAwesome),
    EXPORTS("My Exports", Icons.Rounded.MovieCreation),
    DIRECTOR("AI Director", Icons.Rounded.SmartToy),
}

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure App Check with launch intent BEFORE rendering Compose UI or creating ViewModels.
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            CineCutTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    CineCutRoot()
                }
            }
        }
    }
}

@Composable
fun CineCutRoot(auth: FirebaseAuth = Firebase.auth) {
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
    val user = currentUser

    if (user == null) {
        AuthScreen(onAuthSuccess = {})
    } else {
        val uid = user.uid
        key(uid) {
            AuthenticatedStudioShell(
                currentUserId = uid,
                userDisplayName = user.displayName ?: user.email,
            )
        }
    }
}

@Composable
private fun AuthenticatedStudioShell(
    currentUserId: String,
    userDisplayName: String?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: CineCutViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                CineCutViewModel(
                    historyRepository = EditHistoryRepository(db),
                    aiRepository = AiDirectorRepository(),
                    currentUserId = currentUserId,
                )
            }
        }
    )

    val studioState by viewModel.studioState.collectAsStateWithLifecycle()
    val historyState by viewModel.historyState.collectAsStateWithLifecycle()
    val directorState by viewModel.directorState.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(StudioTab.AUTO_STUDIO) }

    if (currentTab != StudioTab.AUTO_STUDIO) {
        BackHandler {
            currentTab = StudioTab.AUTO_STUDIO
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.navigationBars,
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        windowInsets = WindowInsets.navigationBars,
                    ) {
                        StudioTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = currentTab == tab,
                                onClick = { currentTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .statusBarsPadding(),
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        StudioTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = currentTab == tab,
                                onClick = { currentTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }

                when (currentTab) {
                    StudioTab.AUTO_STUDIO -> {
                        StudioScreen(
                            state = studioState,
                            userDisplayName = userDisplayName,
                            onVideoPicked = { uri -> viewModel.onVideoSelected(context, uri) },
                            onPhotosPicked = { uris -> viewModel.onCandidatePhotosSelected(uris) },
                            onRemovePhoto = { uri -> viewModel.removeCandidatePhoto(uri) },
                            onMusicPromptChanged = { prompt -> viewModel.onMusicPromptChanged(prompt) },
                            onCustomAudioPicked = { uri -> viewModel.onCustomAudioSelected(context, uri) },
                            onClearCustomAudio = { viewModel.clearCustomAudio() },
                            onResolutionSelected = { res -> viewModel.onResolutionSelected(res) },
                            onAspectRatioSelected = { ratio -> viewModel.onAspectRatioSelected(ratio) },
                            onAutoCraftClicked = { viewModel.runFullAutoCraft(context) },
                            onRemixMusicClicked = { viewModel.regenerateMusicAndReexport(context) },
                            onToggleMusicPreview = { viewModel.toggleMusicPreview(context) },
                            onDismissMessage = { viewModel.dismissBannerOrError() },
                            onSignOutClicked = {
                                signOut(credentialManager = credentialManager, scope = scope)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    StudioTab.EXPORTS -> {
                        EditsLibraryScreen(
                            historyState = historyState,
                            onRenameEdit = { id, title -> viewModel.renameSavedEdit(id, title) },
                            onDeleteEdit = { id -> viewModel.deleteSavedEdit(id) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    StudioTab.DIRECTOR -> {
                        AiDirectorScreen(
                            state = directorState,
                            onSendChat = { msg -> viewModel.sendDirectorChat(msg) },
                            onCoverPromptChanged = { p -> viewModel.onCoverPromptChanged(p) },
                            onCoverAspectSelected = { a -> viewModel.onCoverAspectSelected(a) },
                            onCoverSizeSelected = { s -> viewModel.onCoverSizeSelected(s) },
                            onGenerateCover = { viewModel.generateCoverImage() },
                            onSaveCoverToGallery = { viewModel.saveCoverToGallery(context) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
