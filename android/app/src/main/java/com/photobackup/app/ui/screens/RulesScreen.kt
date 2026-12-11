package com.photobackup.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.photobackup.app.data.local.BackupRuleEntity
import com.photobackup.app.data.local.NetworkMode
import com.photobackup.app.data.local.ServerProfileEntity
import com.photobackup.app.data.remote.DestinationDto
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RulesScreen(
    rules: List<BackupRuleEntity>,
    servers: List<ServerProfileEntity>,
    destinationsByServer: Map<Long, List<DestinationDto>>,
    isSyncRunning: Boolean,
    syncProgressText: String?,
    onSyncAll: () -> Unit,
    onSyncRule: (BackupRuleEntity) -> Unit,
    onToggleRule: (BackupRuleEntity, Boolean) -> Unit,
    onSaveRule: (BackupRuleEntity) -> Unit,
    onDeleteRule: (BackupRuleEntity) -> Unit,
    onPersistFolderUri: (Uri) -> Unit,
    onLoadDestinations: (ServerProfileEntity) -> Unit,
    onCreateDestination: (
        ServerProfileEntity,
        String,
        String,
        String,
        String,
        (DestinationDto) -> Unit,
    ) -> Unit,
) {
    var editingRule by remember { mutableStateOf<BackupRuleEntity?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasAllFilesAccess by remember { mutableStateOf(isAllFilesAccessGranted()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAllFilesAccess = isAllFilesAccessGranted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        floatingActionButton = {
            if (servers.isNotEmpty()) {
                FloatingActionButton(
                    onClick = {
                        editingRule = null
                        showRuleDialog = true
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add Backup Rule")
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Spacer(Modifier.height(4.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Automatic Backup Active",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Watches for new photos & files + checks every 15 min",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Button(
                                onClick = onSyncAll,
                                enabled = rules.any { it.enabled } && !isSyncRunning,
                            ) {
                                Icon(Icons.Default.Sync, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Sync All")
                            }
                        }
                        if (isSyncRunning) {
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            syncProgressText?.let {
                                Spacer(Modifier.height(4.dp))
                                Text(it, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            if (rules.any { it.deleteAfterBackup } && !hasAllFilesAccess) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                text = "All Files Access Recommended",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Android 11+ can block auto-deleting photos taken by the Camera app unless All Files Access is granted.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { openAllFilesAccessSettings(context) }) {
                                Text("Grant All Files Access")
                            }
                        }
                    }
                }
            }

            if (servers.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                "Step 1: Add your Ubuntu server",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Go to the Servers tab to enter your Ubuntu server's Local Wi-Fi URL, optional Remote Internet URL, and API token.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            } else if (rules.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                "No folder backup rules yet",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Tap + to map any Android folder (Camera, Documents, Downloads, etc.) to a destination folder on your Ubuntu server.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            } else {
                items(rules, key = { it.id }) { rule ->
                    val serverName = servers.firstOrNull { it.id == rule.serverId }?.name ?: "Unknown server"
                    RuleCard(
                        rule = rule,
                        serverName = serverName,
                        onToggle = { onToggleRule(rule, it) },
                        onSyncNow = { onSyncRule(rule) },
                        onEdit = {
                            editingRule = rule
                            showRuleDialog = true
                        },
                        onDelete = { onDeleteRule(rule) },
                    )
                }
            }

            item { Spacer(Modifier.height(80.dp)) }
        }
    }

    if (showRuleDialog && servers.isNotEmpty()) {
        RuleEditorDialog(
            initial = editingRule,
            servers = servers,
            destinationsByServer = destinationsByServer,
            onPersistFolderUri = onPersistFolderUri,
            onLoadDestinations = onLoadDestinations,
            onCreateDestination = onCreateDestination,
            onDismiss = { showRuleDialog = false },
            onSave = { saved ->
                onSaveRule(saved)
                showRuleDialog = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleCard(
    rule: BackupRuleEntity,
    serverName: String,
    onToggle: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = rule.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${rule.sourceFolderDisplay}  →  $serverName / ${rule.destinationName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = rule.enabled, onCheckedChange = onToggle)
            }

            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AssistChip(
                    onClick = {},
                    label = { Text(rule.networkMode.label, style = MaterialTheme.typography.labelSmall) },
                )
                if (rule.deleteAfterBackup) {
                    AssistChip(
                        onClick = {},
                        label = { Text("Delete after verified backup", style = MaterialTheme.typography.labelSmall) },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            labelColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    )
                }
                if (rule.requireCharging) {
                    AssistChip(
                        onClick = {},
                        label = { Text("Charging only", style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            val lastTime = rule.lastSyncAtMs?.let { formatter.format(Date(it)) } ?: "Never"
            Text(
                text = "Last sync ($lastTime): ${rule.lastSyncSummary}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = onSyncNow) {
                    Icon(Icons.Default.CloudUpload, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Sync Now")
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit rule")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete rule")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditorDialog(
    initial: BackupRuleEntity?,
    servers: List<ServerProfileEntity>,
    destinationsByServer: Map<Long, List<DestinationDto>>,
    onPersistFolderUri: (Uri) -> Unit,
    onLoadDestinations: (ServerProfileEntity) -> Unit,
    onCreateDestination: (
        ServerProfileEntity,
        String,
        String,
        String,
        String,
        (DestinationDto) -> Unit,
    ) -> Unit,
    onDismiss: () -> Unit,
    onSave: (BackupRuleEntity) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var selectedServerId by remember { mutableStateOf(initial?.serverId ?: servers.first().id) }
    var destinationId by remember { mutableStateOf(initial?.destinationId ?: "") }
    var destinationName by remember { mutableStateOf(initial?.destinationName ?: "") }
    var sourceTreeUri by remember { mutableStateOf(initial?.sourceTreeUri ?: "") }
    var sourceFolderDisplay by remember { mutableStateOf(initial?.sourceFolderDisplay ?: "") }
    var includeSubfolders by remember { mutableStateOf(initial?.includeSubfolders ?: true) }
    var networkMode by remember { mutableStateOf(initial?.networkMode ?: NetworkMode.WIFI_ONLY_LOCAL) }
    var requireCharging by remember { mutableStateOf(initial?.requireCharging ?: false) }
    var deleteAfterBackup by remember { mutableStateOf(initial?.deleteAfterBackup ?: false) }

    var serverMenuExpanded by remember { mutableStateOf(false) }
    var destMenuExpanded by remember { mutableStateOf(false) }
    var showNewDestDialog by remember { mutableStateOf(false) }

    val selectedServer = servers.firstOrNull { it.id == selectedServerId } ?: servers.first()
    val remoteDestinations = destinationsByServer[selectedServer.id].orEmpty()

    LaunchedEffect(selectedServer.id) {
        if (destinationsByServer[selectedServer.id].isNullOrEmpty()) {
            onLoadDestinations(selectedServer)
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            onPersistFolderUri(uri)
            sourceTreeUri = uri.toString()
            val readable = uri.lastPathSegment?.substringAfter(":", uri.lastPathSegment ?: "Selected Folder")
                ?: "Selected Folder"
            sourceFolderDisplay = readable
            if (name.isBlank()) {
                name = readable.substringAfterLast("/")
            }
        }
    }

    val canSave = name.isNotBlank() && sourceTreeUri.isNotBlank() && destinationId.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Backup Rule" else "Edit Backup Rule") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Rule Name (e.g. Camera Photos)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Android Folder Picker (SAF)
                OutlinedButton(
                    onClick = { folderPicker.launch(null) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (sourceFolderDisplay.isBlank()) "Pick Android Folder"
                        else "Folder: $sourceFolderDisplay"
                    )
                }

                // Server dropdown
                ExposedDropdownMenuBox(
                    expanded = serverMenuExpanded,
                    onExpandedChange = { serverMenuExpanded = it },
                ) {
                    OutlinedTextField(
                        value = selectedServer.name,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Ubuntu Server") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(serverMenuExpanded) },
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
                                    destinationId = ""
                                    destinationName = ""
                                    serverMenuExpanded = false
                                },
                            )
                        }
                    }
                }

                // Destination dropdown + refresh + create inline
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ExposedDropdownMenuBox(
                        expanded = destMenuExpanded,
                        onExpandedChange = { destMenuExpanded = it },
                        modifier = Modifier.weight(1f),
                    ) {
                        OutlinedTextField(
                            value = destinationName.ifBlank { destinationId },
                            onValueChange = {
                                destinationId = it
                                destinationName = it
                            },
                            label = { Text("Server Destination") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(destMenuExpanded) },
                            modifier = Modifier
                                .menuAnchor()
                                .fillMaxWidth(),
                        )
                        ExposedDropdownMenu(
                            expanded = destMenuExpanded,
                            onDismissRequest = { destMenuExpanded = false },
                        ) {
                            remoteDestinations.forEach { dest ->
                                DropdownMenuItem(
                                    text = { Text("${dest.name} (${dest.id})") },
                                    onClick = {
                                        destinationId = dest.id
                                        destinationName = dest.name
                                        destMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                    IconButton(onClick = { onLoadDestinations(selectedServer) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh destinations")
                    }
                }

                TextButton(onClick = { showNewDestDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Create new destination folder on Ubuntu")
                }

                // Network mode selection (Wi-Fi Only vs Remote Internet)
                Text(
                    "Network Mode",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                NetworkMode.entries.forEach { mode ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RadioButton(
                            selected = networkMode == mode,
                            onClick = { networkMode = mode },
                        )
                        Column(Modifier.weight(1f)) {
                            Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                mode.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Toggles
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Include subfolders", modifier = Modifier.weight(1f))
                    Switch(checked = includeSubfolders, onCheckedChange = { includeSubfolders = it })
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Only while charging", modifier = Modifier.weight(1f))
                    Switch(checked = requireCharging, onCheckedChange = { requireCharging = it })
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Delete local file after backup",
                            color = if (deleteAfterBackup) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "Only deletes after Ubuntu confirms exact SHA-256 match.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = deleteAfterBackup, onCheckedChange = { deleteAfterBackup = it })
                }

                if (deleteAfterBackup && !isAllFilesAccessGranted()) {
                    val dialogContext = LocalContext.current
                    OutlinedButton(
                        onClick = { openAllFilesAccessSettings(dialogContext) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Grant All Files Access (for reliable delete)")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    onSave(
                        BackupRuleEntity(
                            id = initial?.id ?: 0L,
                            name = name.trim(),
                            serverId = selectedServer.id,
                            destinationId = destinationId.trim(),
                            destinationName = destinationName.trim().ifBlank { destinationId.trim() },
                            sourceTreeUri = sourceTreeUri,
                            sourceFolderDisplay = sourceFolderDisplay,
                            includeSubfolders = includeSubfolders,
                            networkMode = networkMode,
                            requireCharging = requireCharging,
                            deleteAfterBackup = deleteAfterBackup,
                            enabled = initial?.enabled ?: true,
                            lastSyncAtMs = initial?.lastSyncAtMs,
                            lastSyncSummary = initial?.lastSyncSummary ?: "Never synced",
                        )
                    )
                },
            ) {
                Text("Save Rule")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )

    if (showNewDestDialog) {
        CreateDestinationDialog(
            serverName = selectedServer.name,
            onDismiss = { showNewDestDialog = false },
            onCreate = { id, label, path, organizeBy ->
                onCreateDestination(selectedServer, id, label, path, organizeBy) { created ->
                    destinationId = created.id
                    destinationName = created.name
                }
                showNewDestDialog = false
            },
        )
    }
}

private fun isAllFilesAccessGranted(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

private fun openAllFilesAccessSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val appSpecific = Intent(
        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    runCatching { context.startActivity(appSpecific) }.onFailure {
        val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(fallback) }
    }
}
