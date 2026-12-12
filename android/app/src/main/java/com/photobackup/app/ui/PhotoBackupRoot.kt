package com.photobackup.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.photobackup.app.ui.screens.ActivityScreen
import com.photobackup.app.ui.screens.GalleryScreen
import com.photobackup.app.ui.screens.RulesScreen
import com.photobackup.app.ui.screens.ServersScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoBackupRoot(viewModel: MainViewModel) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val destinationsByServer by viewModel.destinationsByServer.collectAsStateWithLifecycle()
    val isSyncRunning by viewModel.isSyncRunning.collectAsStateWithLifecycle()
    val syncProgressText by viewModel.syncProgressText.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val banner by viewModel.banner.collectAsStateWithLifecycle()
    val galleryState by viewModel.galleryState.collectAsStateWithLifecycle()
    val fileInfoSheet by viewModel.fileInfoSheet.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(banner) {
        banner?.let {
            snackbarHostState.showSnackbar(it.message)
            viewModel.dismissBanner()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (selectedTab) {
                            0 -> "Backup Rules"
                            1 -> "Server Gallery"
                            2 -> "Ubuntu Servers"
                            else -> "Activity Logs"
                        }
                    )
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.FolderCopy, contentDescription = "Rules") },
                    label = { Text("Rules") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.PhotoLibrary, contentDescription = "Gallery") },
                    label = { Text("Gallery") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.CloudQueue, contentDescription = "Servers") },
                    label = { Text("Servers") },
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.History, contentDescription = "Activity") },
                    label = { Text("Activity") },
                )
            }
        },
    ) { innerPadding ->
        Box(Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> RulesScreen(
                    rules = rules,
                    servers = servers,
                    destinationsByServer = destinationsByServer,
                    isSyncRunning = isSyncRunning,
                    syncProgressText = syncProgressText,
                    onSyncAll = viewModel::syncAllNow,
                    onSyncRule = viewModel::syncRuleNow,
                    onToggleRule = viewModel::toggleRuleEnabled,
                    onSaveRule = viewModel::saveRule,
                    onDeleteRule = viewModel::deleteRule,
                    onPersistFolderUri = viewModel::persistFolderUri,
                    onLoadDestinations = viewModel::loadDestinations,
                    onCreateDestination = viewModel::createRemoteDestination,
                )

                1 -> GalleryScreen(
                    servers = servers,
                    destinationsByServer = destinationsByServer,
                    galleryState = galleryState,
                    fileInfoSheet = fileInfoSheet,
                    isBusy = isBusy,
                    onLoadDestinations = viewModel::loadDestinations,
                    onLoadGallery = viewModel::loadGallery,
                    onToggleFavorite = viewModel::toggleGalleryFavorite,
                    onDeleteFromServer = viewModel::deleteGalleryFilesFromServer,
                    onSaveToPhone = viewModel::saveGalleryPhotosToPhone,
                    onSharePhotos = viewModel::shareGalleryPhotos,
                    onLoadFileInfo = viewModel::loadFileInfo,
                    onDismissFileInfo = viewModel::dismissFileInfo,
                )

                2 -> ServersScreen(
                    servers = servers,
                    destinationsByServer = destinationsByServer,
                    isBusy = isBusy,
                    onSaveServer = viewModel::saveServer,
                    onDeleteServer = viewModel::deleteServer,
                    onTestServer = viewModel::testServer,
                    onLoadDestinations = viewModel::loadDestinations,
                    onCreateDestination = viewModel::createRemoteDestination,
                    onUpdateDestination = viewModel::updateRemoteDestination,
                    onDeleteDestination = viewModel::deleteRemoteDestination,
                    onReindexDestination = viewModel::reindexRemoteDestination,
                )

                else -> ActivityScreen(
                    logs = logs,
                    onClearLogs = viewModel::clearLogs,
                )
            }
        }
    }
}
