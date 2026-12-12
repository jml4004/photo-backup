package com.photobackup.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.photobackup.app.data.local.ServerProfileEntity
import com.photobackup.app.data.remote.DestinationDto
import com.photobackup.app.data.remote.RemotePhotoDto
import com.photobackup.app.ui.GalleryUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    servers: List<ServerProfileEntity>,
    destinationsByServer: Map<Long, List<DestinationDto>>,
    galleryState: GalleryUiState,
    isBusy: Boolean,
    onLoadDestinations: (ServerProfileEntity) -> Unit,
    onLoadGallery: (ServerProfileEntity, String, Boolean) -> Unit,
    onSavePhotoToPhone: (RemotePhotoDto) -> Unit,
) {
    if (servers.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text(
                        "No Ubuntu server configured",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Add your Ubuntu server in the Servers tab first to browse backed-up photos here.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        return
    }

    var selectedServerId by remember(servers) {
        mutableStateOf(galleryState.serverId ?: servers.first().id)
    }
    val selectedServer = servers.firstOrNull { it.id == selectedServerId } ?: servers.first()
    val destinations = destinationsByServer[selectedServer.id].orEmpty()

    var selectedDestId by remember(selectedServer.id, destinations) {
        mutableStateOf(
            galleryState.destinationId?.takeIf { id -> destinations.any { it.id == id } }
                ?: destinations.firstOrNull()?.id
                ?: galleryState.destinationId.orEmpty()
        )
    }

    var serverMenuExpanded by remember { mutableStateOf(false) }
    var destMenuExpanded by remember { mutableStateOf(false) }
    var viewingIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(selectedServer.id) {
        if (destinationsByServer[selectedServer.id].isNullOrEmpty()) {
            onLoadDestinations(selectedServer)
        }
    }

    LaunchedEffect(selectedServer.id, selectedDestId) {
        if (
            selectedDestId.isNotBlank() &&
            (galleryState.serverId != selectedServer.id ||
                galleryState.destinationId != selectedDestId ||
                galleryState.photos.isEmpty()) &&
            !galleryState.isLoading
        ) {
            onLoadGallery(selectedServer, selectedDestId, true)
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Filter / Selector Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (servers.size > 1) {
                    ExposedDropdownMenuBox(
                        expanded = serverMenuExpanded,
                        onExpandedChange = { serverMenuExpanded = it },
                        modifier = Modifier.weight(1f),
                    ) {
                        OutlinedTextField(
                            value = selectedServer.name,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("Server") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(serverMenuExpanded) },
                            singleLine = true,
                            modifier = Modifier
                                .menuAnchor()
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = serverMenuExpanded,
                            onDismissRequest = { serverMenuExpanded = false },
                        ) {
                            servers.forEach { srv ->
                                DropdownMenuItem(
                                    text = { Text(srv.name) },
                                    onClick = {
                                        selectedServerId = srv.id
                                        selectedDestId = ""
                                        serverMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = destMenuExpanded,
                    onExpandedChange = { destMenuExpanded = it },
                    modifier = Modifier.weight(1f),
                ) {
                    val destLabel = destinations.firstOrNull { it.id == selectedDestId }?.name
                        ?: selectedDestId.ifBlank { "Select destination" }
                    OutlinedTextField(
                        value = destLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Destination") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(destMenuExpanded) },
                        singleLine = true,
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = destMenuExpanded,
                        onDismissRequest = { destMenuExpanded = false },
                    ) {
                        destinations.forEach { dest ->
                            DropdownMenuItem(
                                text = { Text("${dest.name} (${dest.fileCount})") },
                                onClick = {
                                    selectedDestId = dest.id
                                    destMenuExpanded = false
                                    onLoadGallery(selectedServer, dest.id, true)
                                },
                            )
                        }
                    }
                }

                IconButton(
                    enabled = !galleryState.isLoading,
                    onClick = {
                        onLoadDestinations(selectedServer)
                        if (selectedDestId.isNotBlank()) {
                            onLoadGallery(selectedServer, selectedDestId, true)
                        }
                    },
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh gallery")
                }
            }

            if (galleryState.totalCount > 0) {
                Text(
                    text = "Showing ${galleryState.photos.size} of ${galleryState.totalCount} photos on ${selectedServer.name}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Body
        when {
            galleryState.isLoading && galleryState.photos.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            galleryState.error != null && galleryState.photos.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            galleryState.error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = {
                                if (selectedDestId.isNotBlank()) {
                                    onLoadGallery(selectedServer, selectedDestId, true)
                                } else {
                                    onLoadDestinations(selectedServer)
                                }
                            }
                        ) {
                            Text("Retry")
                        }
                    }
                }
            }

            galleryState.photos.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "No photos found in this destination yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            else -> {
                val context = LocalContext.current
                val baseUrl = galleryState.resolvedBaseUrl.trimEnd('/')
                val token = galleryState.apiToken

                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(galleryState.photos, key = { _, p -> p.id }) { index, photo ->
                        val relUrl = photo.thumbnailUrl.ifBlank { photo.contentUrl }
                        val thumbUrl = "$baseUrl/${relUrl.trimStart('/')}?max_size=400"
                        val request = remember(thumbUrl, token) {
                            ImageRequest.Builder(context)
                                .data(thumbUrl)
                                .addHeader("Authorization", "Bearer $token")
                                .crossfade(true)
                                .build()
                        }

                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { viewingIndex = index },
                        ) {
                            AsyncImage(
                                model = request,
                                contentDescription = photo.filename,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    if (galleryState.hasMore) {
                        item(span = { GridItemSpan(3) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (galleryState.isLoading) {
                                    CircularProgressIndicator()
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            onLoadGallery(selectedServer, selectedDestId, false)
                                        }
                                    ) {
                                        Text("Load More (${galleryState.totalCount - galleryState.photos.size} remaining)")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Full-screen Photo Lightbox
    viewingIndex?.let { currentIdx ->
        val photo = galleryState.photos.getOrNull(currentIdx)
        if (photo != null) {
            FullScreenPhotoDialog(
                photo = photo,
                index = currentIdx,
                totalLoaded = galleryState.photos.size,
                baseUrl = galleryState.resolvedBaseUrl,
                token = galleryState.apiToken,
                isBusy = isBusy,
                onDismiss = { viewingIndex = null },
                onPrevious = { if (currentIdx > 0) viewingIndex = currentIdx - 1 },
                onNext = { if (currentIdx < galleryState.photos.lastIndex) viewingIndex = currentIdx + 1 },
                onDownload = { onSavePhotoToPhone(photo) },
            )
        }
    }
}

@Composable
private fun FullScreenPhotoDialog(
    photo: RemotePhotoDto,
    index: Int,
    totalLoaded: Int,
    baseUrl: String,
    token: String,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDownload: () -> Unit,
) {
    val context = LocalContext.current
    val fullUrl = "${baseUrl.trimEnd('/')}/${photo.contentUrl.trimStart('/')}"
    val request = remember(fullUrl, token) {
        ImageRequest.Builder(context)
            .data(fullUrl)
            .addHeader("Authorization", "Bearer $token")
            .crossfade(true)
            .build()
    }

    var scale by remember(photo.id) { mutableFloatStateOf(1f) }
    var offset by remember(photo.id) { mutableStateOf(Offset.Zero) }

    val dateFormatter = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()) }
    val dateLabel = photo.modifiedAt?.takeIf { it > 0.0 }?.let {
        dateFormatter.format(Date((it * 1000.0).toLong()))
    } ?: photo.relativePath.substringBeforeLast('/', "")
    val sizeMb = "%.2f MB".format(photo.sizeBytes / 1_048_576.0)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            // Zoomable full-resolution image
            AsyncImage(
                model = request,
                contentDescription = photo.filename,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(photo.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = newScale
                            offset = if (newScale > 1f) offset + pan else Offset.Zero
                        }
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )

            // Top overlay bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color(0x99000000))
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        photo.filename,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOf(dateLabel, sizeMb).filter { it.isNotBlank() }.joinToString(" • "),
                        color = Color(0xCCFFFFFF),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(enabled = !isBusy, onClick = onDownload) {
                    Icon(
                        Icons.Default.Download,
                        contentDescription = "Save to phone",
                        tint = Color.White,
                    )
                }
            }

            // Bottom navigation bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color(0x99000000))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                IconButton(enabled = index > 0, onClick = onPrevious) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Previous photo",
                        tint = if (index > 0) Color.White else Color.Gray,
                    )
                }
                Text(
                    "${index + 1} / $totalLoaded",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
                IconButton(enabled = index < totalLoaded - 1, onClick = onNext) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Next photo",
                        tint = if (index < totalLoaded - 1) Color.White else Color.Gray,
                    )
                }
            }
        }
    }
}
