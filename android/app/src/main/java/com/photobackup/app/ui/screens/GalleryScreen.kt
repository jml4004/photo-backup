package com.photobackup.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircleFilled
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.photobackup.app.data.local.ServerProfileEntity
import com.photobackup.app.data.remote.DestinationDto
import com.photobackup.app.data.remote.RemoteFileInfoDto
import com.photobackup.app.data.remote.RemotePhotoDto
import com.photobackup.app.ui.GalleryUiState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private sealed interface GalleryGridEntry {
    data class MonthHeader(val title: String) : GalleryGridEntry
    data class MediaItem(val photo: RemotePhotoDto, val flatIndex: Int) : GalleryGridEntry
}

private val pathYearMonthRegex = Regex("""(?:^|/)(199\d|20\d{2})/(0[1-9]|1[0-2])(?:/|$)""")

private fun monthHeaderForPhoto(photo: RemotePhotoDto): String {
    val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    if (photo.modifiedAt != null && photo.modifiedAt > 0.0) {
        return monthFmt.format(Date((photo.modifiedAt * 1000.0).toLong()))
    }
    val m = pathYearMonthRegex.find(photo.relativePath)
    if (m != null) {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val parsed = runCatching { parser.parse("${m.groupValues[1]}-${m.groupValues[2]}-01") }.getOrNull()
        if (parsed != null) return monthFmt.format(parsed)
    }
    return "Other"
}

private fun launchShareChooser(context: Context, items: List<Pair<Uri, String>>) {
    if (items.isEmpty()) return
    val intent = if (items.size == 1) {
        val (uri, mime) = items.first()
        Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        val uris = ArrayList<Uri>(items.map { it.first })
        val allImages = items.all { it.second.startsWith("image/") }
        val allVideos = items.all { it.second.startsWith("video/") }
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = when {
                allImages -> "image/*"
                allVideos -> "video/*"
                else -> "*/*"
            }
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    val chooser = Intent.createChooser(intent, "Share media").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(
    servers: List<ServerProfileEntity>,
    destinationsByServer: Map<Long, List<DestinationDto>>,
    galleryState: GalleryUiState,
    fileInfoSheet: RemoteFileInfoDto?,
    isBusy: Boolean,
    onLoadDestinations: (ServerProfileEntity) -> Unit,
    onLoadGallery: (
        server: ServerProfileEntity,
        destinationId: String,
        reset: Boolean,
        mediaFilter: String,
        favoritesOnly: Boolean,
        selectedYear: Int?,
        searchQuery: String,
    ) -> Unit,
    onToggleFavorite: (List<RemotePhotoDto>, Boolean) -> Unit,
    onDeleteFromServer: (List<RemotePhotoDto>, () -> Unit) -> Unit,
    onSaveToPhone: (List<RemotePhotoDto>, () -> Unit) -> Unit,
    onSharePhotos: (List<RemotePhotoDto>, (List<Pair<Uri, String>>) -> Unit) -> Unit,
    onLoadFileInfo: (RemotePhotoDto) -> Unit,
    onDismissFileInfo: () -> Unit,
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
                        "Add your Ubuntu server in the Servers tab first to browse backed-up photos and videos here.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        return
    }

    val context = LocalContext.current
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
    var searchText by remember { mutableStateOf(galleryState.searchQuery) }
    var showSearchBar by remember { mutableStateOf(false) }

    // Viewer state
    var viewerStartIndex by remember { mutableStateOf<Int?>(null) }
    var viewerAutoSlideshow by remember { mutableStateOf(false) }

    // Multi-select batch state
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var pendingDeleteItems by remember { mutableStateOf<List<RemotePhotoDto>>(emptyList()) }

    val inSelectionMode = selectedIds.isNotEmpty()
    val selectedPhotos = remember(selectedIds, galleryState.photos) {
        galleryState.photos.filter { it.id in selectedIds }
    }

    fun reload(
        reset: Boolean = true,
        mediaFilter: String = galleryState.mediaFilter,
        favoritesOnly: Boolean = galleryState.favoritesOnly,
        year: Int? = galleryState.selectedYear,
        query: String = searchText,
    ) {
        if (selectedDestId.isBlank()) return
        onLoadGallery(selectedServer, selectedDestId, reset, mediaFilter, favoritesOnly, year, query)
    }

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
            reload(reset = true)
        }
    }

    // Group loaded items under Month/Year headers
    val gridEntries = remember(galleryState.photos) {
        buildList<GalleryGridEntry> {
            var lastHeader: String? = null
            galleryState.photos.forEachIndexed { idx, photo ->
                val header = monthHeaderForPhoto(photo)
                if (header != lastHeader) {
                    add(GalleryGridEntry.MonthHeader(header))
                    lastHeader = header
                }
                add(GalleryGridEntry.MediaItem(photo, idx))
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (inSelectionMode) {
            // Contextual Multi-Select Action Bar
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    IconButton(onClick = { selectedIds = emptySet() }) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel selection")
                    }
                    Text(
                        "${selectedPhotos.size} selected",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    val allFav = selectedPhotos.isNotEmpty() && selectedPhotos.all { it.isFavorite }
                    IconButton(
                        enabled = !isBusy,
                        onClick = {
                            onToggleFavorite(selectedPhotos, !allFav)
                            selectedIds = emptySet()
                        },
                    ) {
                        Icon(
                            if (allFav) Icons.Default.Star else Icons.Outlined.StarBorder,
                            contentDescription = "Favorite selected",
                        )
                    }
                    IconButton(
                        enabled = !isBusy,
                        onClick = {
                            onSharePhotos(selectedPhotos) { prepared ->
                                launchShareChooser(context, prepared)
                                selectedIds = emptySet()
                            }
                        },
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Share selected")
                    }
                    IconButton(
                        enabled = !isBusy,
                        onClick = {
                            onSaveToPhone(selectedPhotos) { selectedIds = emptySet() }
                        },
                    ) {
                        Icon(Icons.Default.Download, contentDescription = "Save selected to phone")
                    }
                    IconButton(
                        enabled = !isBusy,
                        onClick = { pendingDeleteItems = selectedPhotos },
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete selected from server",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        } else {
            // Standard Selector + Search + Filter Chips Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                            ?: selectedDestId.ifBlank { "Destination" }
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
                                        onLoadGallery(
                                            selectedServer,
                                            dest.id,
                                            true,
                                            galleryState.mediaFilter,
                                            galleryState.favoritesOnly,
                                            null,
                                            searchText,
                                        )
                                    },
                                )
                            }
                        }
                    }

                    IconButton(onClick = { showSearchBar = !showSearchBar }) {
                        Icon(Icons.Default.Search, contentDescription = "Search photos")
                    }
                    IconButton(
                        enabled = galleryState.photos.isNotEmpty(),
                        onClick = {
                            viewerAutoSlideshow = true
                            viewerStartIndex = 0
                        },
                    ) {
                        Icon(Icons.Default.Slideshow, contentDescription = "Start slideshow")
                    }
                    IconButton(
                        enabled = !galleryState.isLoading,
                        onClick = {
                            onLoadDestinations(selectedServer)
                            reload(reset = true)
                        },
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }

                if (showSearchBar || searchText.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedTextField(
                            value = searchText,
                            onValueChange = { searchText = it },
                            placeholder = { Text("Search filename or date (e.g. 2025/07)") },
                            singleLine = true,
                            trailingIcon = {
                                if (searchText.isNotBlank()) {
                                    IconButton(
                                        onClick = {
                                            searchText = ""
                                            reload(reset = true, query = "")
                                        }
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        Button(onClick = { reload(reset = true, query = searchText) }) {
                            Text("Go")
                        }
                    }
                }

                // Filter Chips Row: Favorites, All/Photos/Videos, Years
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    FilterChip(
                        selected = galleryState.favoritesOnly,
                        onClick = { reload(reset = true, favoritesOnly = !galleryState.favoritesOnly) },
                        label = { Text("Favorites") },
                        leadingIcon = {
                            Icon(
                                if (galleryState.favoritesOnly) Icons.Default.Star else Icons.Outlined.StarBorder,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                    listOf("all" to "All", "photos" to "Photos", "videos" to "Videos").forEach { (key, label) ->
                        FilterChip(
                            selected = galleryState.mediaFilter == key,
                            onClick = { reload(reset = true, mediaFilter = key) },
                            label = { Text(label) },
                        )
                    }
                    if (galleryState.availableYears.isNotEmpty()) {
                        FilterChip(
                            selected = galleryState.selectedYear == null,
                            onClick = { reload(reset = true, year = null) },
                            label = { Text("All Years") },
                        )
                        galleryState.availableYears.forEach { yr ->
                            FilterChip(
                                selected = galleryState.selectedYear == yr,
                                onClick = {
                                    val nextYr = if (galleryState.selectedYear == yr) null else yr
                                    reload(reset = true, year = nextYr)
                                },
                                label = { Text(yr.toString()) },
                            )
                        }
                    }
                }

                if (galleryState.totalCount > 0) {
                    Text(
                        text = "Showing ${galleryState.photos.size} of ${galleryState.totalCount} items • Long-press to select",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Main Grid Body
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
                        Button(onClick = { reload(reset = true) }) { Text("Retry") }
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
                        if (galleryState.favoritesOnly) "No favorite items yet. Star a photo to see it here."
                        else "No matching photos or videos found.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            else -> {
                val baseUrl = galleryState.resolvedBaseUrl.trimEnd('/')
                val token = galleryState.apiToken

                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    gridEntries.forEach { entry ->
                        when (entry) {
                            is GalleryGridEntry.MonthHeader -> {
                                item(
                                    key = "header_${entry.title}",
                                    span = { GridItemSpan(3) },
                                ) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(
                                            start = 8.dp,
                                            top = 12.dp,
                                            bottom = 6.dp,
                                        ),
                                    )
                                }
                            }

                            is GalleryGridEntry.MediaItem -> {
                                val photo = entry.photo
                                val isSelected = photo.id in selectedIds
                                item(key = "media_${photo.id}") {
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
                                            .background(Color(0xFF1A222A))
                                            .then(
                                                if (isSelected) {
                                                    Modifier.border(
                                                        3.dp,
                                                        MaterialTheme.colorScheme.primary,
                                                    )
                                                } else Modifier
                                            )
                                            .combinedClickable(
                                                onClick = {
                                                    if (inSelectionMode) {
                                                        selectedIds = if (isSelected) {
                                                            selectedIds - photo.id
                                                        } else {
                                                            selectedIds + photo.id
                                                        }
                                                    } else {
                                                        viewerAutoSlideshow = false
                                                        viewerStartIndex = entry.flatIndex
                                                    }
                                                },
                                                onLongClick = {
                                                    selectedIds = selectedIds + photo.id
                                                },
                                            ),
                                    ) {
                                        AsyncImage(
                                            model = request,
                                            contentDescription = photo.filename,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )

                                        // Video badge
                                        if (photo.mediaType == "video") {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.Center)
                                                    .background(Color(0x88000000), CircleShape)
                                                    .padding(4.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.PlayCircleFilled,
                                                    contentDescription = "Video",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(30.dp),
                                                )
                                            }
                                        }

                                        // Favorite badge
                                        if (photo.isFavorite) {
                                            Icon(
                                                Icons.Default.Star,
                                                contentDescription = "Favorite",
                                                tint = Color(0xFFFFD54F),
                                                modifier = Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .padding(4.dp)
                                                    .size(18.dp),
                                            )
                                        }

                                        // Multi-select checkmark
                                        if (isSelected) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color(0x44000000)),
                                            )
                                            Icon(
                                                Icons.Default.CheckCircle,
                                                contentDescription = "Selected",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(6.dp)
                                                    .size(22.dp),
                                            )
                                        }
                                    }
                                }
                            }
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
                                    OutlinedButton(onClick = { reload(reset = false) }) {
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

    // Full-screen Swipeable Viewer + Video Player + Slideshow + Info
    viewerStartIndex?.let { startIdx ->
        if (galleryState.photos.isNotEmpty()) {
            FullScreenGalleryPagerDialog(
                photos = galleryState.photos,
                hasMore = galleryState.hasMore,
                isLoadingMore = galleryState.isLoading,
                initialIndex = startIdx.coerceIn(0, galleryState.photos.lastIndex),
                initialSlideshow = viewerAutoSlideshow,
                baseUrl = galleryState.resolvedBaseUrl,
                token = galleryState.apiToken,
                isBusy = isBusy,
                onLoadMore = { reload(reset = false) },
                onDismiss = {
                    viewerStartIndex = null
                    viewerAutoSlideshow = false
                },
                onToggleFavorite = { item -> onToggleFavorite(listOf(item), !item.isFavorite) },
                onShare = { item ->
                    onSharePhotos(listOf(item)) { prepared -> launchShareChooser(context, prepared) }
                },
                onSaveToPhone = { item -> onSaveToPhone(listOf(item)) {} },
                onRequestDelete = { item -> pendingDeleteItems = listOf(item) },
                onRequestInfo = onLoadFileInfo,
            )
        } else {
            viewerStartIndex = null
        }
    }

    // Confirm Permanent Delete from Ubuntu Server
    if (pendingDeleteItems.isNotEmpty()) {
        val count = pendingDeleteItems.size
        AlertDialog(
            onDismissRequest = { pendingDeleteItems = emptyList() },
            title = {
                Text(if (count == 1) "Delete from Ubuntu Server?" else "Delete $count Files from Server?")
            },
            text = {
                Text(
                    if (count == 1) {
                        "This will permanently delete '${pendingDeleteItems.first().filename}' from your Ubuntu server disk."
                    } else {
                        "This will permanently delete $count selected files from your Ubuntu server disk."
                    }
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        val toDelete = pendingDeleteItems
                        pendingDeleteItems = emptyList()
                        onDeleteFromServer(toDelete) {
                            selectedIds = emptySet()
                            if (galleryState.photos.size <= toDelete.size) {
                                viewerStartIndex = null
                            }
                        }
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItems = emptyList() }) { Text("Cancel") }
            },
        )
    }

    // Photo / Video Details Info Dialog
    fileInfoSheet?.let { info ->
        FileInfoDialog(info = info, onDismiss = onDismissFileInfo)
    }
}

@Composable
private fun FullScreenGalleryPagerDialog(
    photos: List<RemotePhotoDto>,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    initialIndex: Int,
    initialSlideshow: Boolean,
    baseUrl: String,
    token: String,
    isBusy: Boolean,
    onLoadMore: () -> Unit,
    onDismiss: () -> Unit,
    onToggleFavorite: (RemotePhotoDto) -> Unit,
    onShare: (RemotePhotoDto) -> Unit,
    onSaveToPhone: (RemotePhotoDto) -> Unit,
    onRequestDelete: (RemotePhotoDto) -> Unit,
    onRequestInfo: (RemotePhotoDto) -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = initialIndex) { photos.size }
    var isSlideshowPlaying by remember { mutableStateOf(initialSlideshow) }
    var isCurrentPageZoomed by remember { mutableStateOf(false) }

    val currentPhoto = photos.getOrNull(pagerState.currentPage) ?: return
    val view = LocalView.current

    // Auto-load next page as user swipes near the end of loaded photos
    LaunchedEffect(pagerState.currentPage, photos.size, hasMore, isLoadingMore) {
        if (hasMore && !isLoadingMore && pagerState.currentPage >= photos.size - 5) {
            onLoadMore()
        }
    }

    DisposableEffect(isSlideshowPlaying) {
        view.keepScreenOn = isSlideshowPlaying
        onDispose { view.keepScreenOn = false }
    }

    // Slideshow auto-advance (every 4 seconds on images)
    LaunchedEffect(isSlideshowPlaying, pagerState.currentPage, photos.size) {
        if (!isSlideshowPlaying || photos.size <= 1) return@LaunchedEffect
        val item = photos.getOrNull(pagerState.currentPage) ?: return@LaunchedEffect
        if (item.mediaType == "video") return@LaunchedEffect
        delay(4_000L)
        val next = (pagerState.currentPage + 1) % photos.size
        pagerState.animateScrollToPage(next)
    }

    val dateFormatter = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()) }
    val dateLabel = currentPhoto.modifiedAt?.takeIf { it > 0.0 }?.let {
        dateFormatter.format(Date((it * 1000.0).toLong()))
    } ?: currentPhoto.relativePath.substringBeforeLast('/', "")
    val sizeMb = "%.2f MB".format(currentPhoto.sizeBytes / 1_048_576.0)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !isCurrentPageZoomed,
                modifier = Modifier.fillMaxSize(),
            ) { pageIndex ->
                val item = photos[pageIndex]
                val fullUrl = "${baseUrl.trimEnd('/')}/${item.contentUrl.trimStart('/')}"

                if (item.mediaType == "video") {
                    if (pageIndex == pagerState.currentPage) {
                        AuthenticatedVideoPlayer(
                            videoUrl = fullUrl,
                            token = token,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(vertical = 64.dp),
                        )
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.PlayCircleFilled,
                                contentDescription = "Video",
                                tint = Color.White,
                                modifier = Modifier.size(64.dp),
                            )
                        }
                    }
                } else {
                    val context = LocalContext.current
                    val request = remember(fullUrl, token) {
                        ImageRequest.Builder(context)
                            .data(fullUrl)
                            .addHeader("Authorization", "Bearer $token")
                            .crossfade(true)
                            .build()
                    }
                    var scale by remember(item.id) { mutableFloatStateOf(1f) }
                    var offset by remember(item.id) { mutableStateOf(Offset.Zero) }

                    LaunchedEffect(pagerState.currentPage, scale) {
                        if (pageIndex == pagerState.currentPage) {
                            isCurrentPageZoomed = scale > 1.05f
                        } else if (scale != 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        }
                    }

                    AsyncImage(
                        model = request,
                        contentDescription = item.filename,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(item.id) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (scale > 1.05f) {
                                            scale = 1f
                                            offset = Offset.Zero
                                        } else {
                                            scale = 2.5f
                                        }
                                    }
                                )
                            }
                            .pointerInput(item.id) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        val pressedCount = event.changes.count { it.pressed }
                                        val zoomChange = event.calculateZoom()
                                        val panChange = event.calculatePan()

                                        // Only consume when pinching (2+ fingers) or already zoomed in.
                                        // At 1x zoom with 1 finger, leave unconsumed so HorizontalPager swipes freely.
                                        if (pressedCount > 1 || scale > 1.05f) {
                                            val newScale = (scale * zoomChange).coerceIn(1f, 5f)
                                            scale = newScale
                                            if (newScale > 1.05f) {
                                                val maxX = (size.width * (newScale - 1f)) / 2f
                                                val maxY = (size.height * (newScale - 1f)) / 2f
                                                offset = Offset(
                                                    x = (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                                    y = (offset.y + panChange.y).coerceIn(-maxY, maxY),
                                                )
                                            } else {
                                                offset = Offset.Zero
                                            }
                                            event.changes.forEach { change ->
                                                if (change.positionChanged()) change.consume()
                                            }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                }
            }

            // Top overlay bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color(0xAA000000))
                    .padding(horizontal = 6.dp, vertical = 8.dp),
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        currentPhoto.filename,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOf(
                            "${pagerState.currentPage + 1}/${photos.size}",
                            dateLabel,
                            sizeMb,
                        ).filter { it.isNotBlank() }.joinToString(" • "),
                        color = Color(0xCCFFFFFF),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { isSlideshowPlaying = !isSlideshowPlaying }) {
                    Icon(
                        if (isSlideshowPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isSlideshowPlaying) "Pause slideshow" else "Play slideshow",
                        tint = if (isSlideshowPlaying) Color(0xFF4FC3F7) else Color.White,
                    )
                }
                IconButton(onClick = { onRequestInfo(currentPhoto) }) {
                    Icon(Icons.Default.Info, contentDescription = "Photo details", tint = Color.White)
                }
            }

            // Bottom Action Bar (Favorite, Share, Save to Phone, Delete from Server)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color(0xAA000000))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                IconButton(onClick = { onToggleFavorite(currentPhoto) }) {
                    Icon(
                        if (currentPhoto.isFavorite) Icons.Default.Star else Icons.Outlined.StarBorder,
                        contentDescription = "Favorite",
                        tint = if (currentPhoto.isFavorite) Color(0xFFFFD54F) else Color.White,
                    )
                }
                IconButton(enabled = !isBusy, onClick = { onShare(currentPhoto) }) {
                    Icon(Icons.Default.Share, contentDescription = "Share", tint = Color.White)
                }
                IconButton(enabled = !isBusy, onClick = { onSaveToPhone(currentPhoto) }) {
                    Icon(Icons.Default.Download, contentDescription = "Save to phone", tint = Color.White)
                }
                IconButton(enabled = !isBusy, onClick = { onRequestDelete(currentPhoto) }) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete from server",
                        tint = Color(0xFFFF8A80),
                    )
                }
            }
        }
    }
}

@Composable
private fun FileInfoDialog(
    info: RemoteFileInfoDto,
    onDismiss: () -> Unit,
) {
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    val modified = info.modifiedAt?.takeIf { it > 0.0 }?.let {
        dateFmt.format(Date((it * 1000.0).toLong()))
    } ?: "Unknown"
    val dims = if (info.width != null && info.height != null) "${info.width} × ${info.height} px" else "—"
    val sizeMb = "%.2f MB (%d bytes)".format(info.sizeBytes / 1_048_576.0, info.sizeBytes)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("File Details") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InfoRow("Filename", info.filename)
                InfoRow("Type", info.mediaType.replaceFirstChar { it.uppercase() })
                InfoRow("Dimensions", dims)
                if (!info.cameraModel.isNullOrBlank()) {
                    InfoRow("Camera", info.cameraModel)
                }
                InfoRow("Size", sizeMb)
                InfoRow("Date Modified", modified)
                InfoRow("Uploaded", info.uploadedAt.take(19).replace('T', ' '))
                InfoRow("Destination", info.destinationId)
                InfoRow("Server Path", info.storedPath.ifBlank { info.relativePath })
                if (!info.deviceId.isNullOrBlank()) {
                    InfoRow("Source Device", info.deviceId)
                }
                InfoRow("SHA-256", info.sha256.take(24) + "…")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
        )
    }
}
