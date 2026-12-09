package com.photobackup.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.photobackup.app.data.local.ServerProfileEntity
import com.photobackup.app.data.remote.DestinationDto

@Composable
fun ServersScreen(
    servers: List<ServerProfileEntity>,
    destinationsByServer: Map<Long, List<DestinationDto>>,
    isBusy: Boolean,
    onSaveServer: (ServerProfileEntity) -> Unit,
    onDeleteServer: (ServerProfileEntity) -> Unit,
    onTestServer: (ServerProfileEntity) -> Unit,
    onLoadDestinations: (ServerProfileEntity) -> Unit,
    onCreateDestination: (
        ServerProfileEntity,
        String,
        String,
        String,
        String,
        (DestinationDto) -> Unit,
    ) -> Unit,
    onUpdateDestination: (
        ServerProfileEntity,
        String,
        String,
        String,
        String,
        Boolean,
    ) -> Unit,
    onDeleteDestination: (ServerProfileEntity, String) -> Unit,
    onReindexDestination: (ServerProfileEntity, String) -> Unit,
) {
    var editingServer by remember { mutableStateOf<ServerProfileEntity?>(null) }
    var showServerDialog by remember { mutableStateOf(false) }
    var creatingDestForServer by remember { mutableStateOf<ServerProfileEntity?>(null) }
    var editingDestPair by remember { mutableStateOf<Pair<ServerProfileEntity, DestinationDto>?>(null) }
    var deletingDestPair by remember { mutableStateOf<Pair<ServerProfileEntity, DestinationDto>?>(null) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingServer = null
                    showServerDialog = true
                }
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add Ubuntu Server")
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
            item { Spacer(Modifier.height(4.dp)) }

            if (servers.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                "No Ubuntu servers configured",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Tap + to connect your Ubuntu backup server. You can enter a Local Wi-Fi URL (e.g. http://192.168.1.50:8000) and an optional Remote Internet URL.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            } else {
                items(servers, key = { it.id }) { server ->
                    val destinations = destinationsByServer[server.id].orEmpty()
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        server.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "Local Wi-Fi: ${server.localUrl.ifBlank { "(not set)" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        "Remote Internet: ${server.remoteUrl.ifBlank { "(not set)" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        editingServer = server
                                        showServerDialog = true
                                    }
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit server")
                                }
                                IconButton(onClick = { onDeleteServer(server) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete server")
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !isBusy,
                                    onClick = { onTestServer(server) },
                                ) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Test & Load")
                                }
                                OutlinedButton(
                                    enabled = !isBusy,
                                    onClick = { creatingDestForServer = server },
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Destination")
                                }
                            }

                            if (destinations.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                HorizontalDivider()
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "Server Destinations (${destinations.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = { onLoadDestinations(server) }) {
                                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                                    }
                                }
                                destinations.forEach { dest ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Folder,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "${dest.name} (${dest.id})" + if (!dest.enabled) " [Disabled]" else "",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Text(
                                                "${dest.path} • ${dest.organizeBy} • ${dest.fileCount} files",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = !isBusy,
                                            onClick = { onReindexDestination(server, dest.id) },
                                        ) {
                                            Text("Reindex")
                                        }
                                        IconButton(
                                            enabled = !isBusy,
                                            onClick = { editingDestPair = server to dest },
                                        ) {
                                            Icon(Icons.Default.Edit, contentDescription = "Edit destination")
                                        }
                                        IconButton(
                                            enabled = !isBusy,
                                            onClick = { deletingDestPair = server to dest },
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "Remove destination")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(80.dp)) }
        }
    }

    if (showServerDialog) {
        ServerEditorDialog(
            initial = editingServer,
            onDismiss = { showServerDialog = false },
            onSave = {
                onSaveServer(it)
                showServerDialog = false
            },
        )
    }

    creatingDestForServer?.let { srv ->
        CreateDestinationDialog(
            serverName = srv.name,
            onDismiss = { creatingDestForServer = null },
            onCreate = { id, label, path, organizeBy ->
                onCreateDestination(srv, id, label, path, organizeBy) {}
                creatingDestForServer = null
            },
        )
    }

    editingDestPair?.let { (srv, dest) ->
        EditDestinationDialog(
            serverName = srv.name,
            destination = dest,
            onDismiss = { editingDestPair = null },
            onSave = { name, path, organizeBy, enabled ->
                onUpdateDestination(srv, dest.id, name, path, organizeBy, enabled)
                editingDestPair = null
            },
        )
    }

    deletingDestPair?.let { (srv, dest) ->
        AlertDialog(
            onDismissRequest = { deletingDestPair = null },
            title = { Text("Remove Destination '${dest.name}'?") },
            text = {
                Text(
                    "This unregisters '${dest.id}' from ${srv.name}. Existing backed-up files on the Ubuntu server disk (${dest.path}) will NOT be deleted."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteDestination(srv, dest.id)
                        deletingDestPair = null
                    }
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingDestPair = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ServerEditorDialog(
    initial: ServerProfileEntity?,
    onDismiss: () -> Unit,
    onSave: (ServerProfileEntity) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "Ubuntu Home Server") }
    var localUrl by remember { mutableStateOf(initial?.localUrl ?: "http://192.168.1.50:8000") }
    var remoteUrl by remember { mutableStateOf(initial?.remoteUrl ?: "") }
    var token by remember { mutableStateOf(initial?.apiToken ?: "") }

    val valid = name.isNotBlank() &&
        (localUrl.isNotBlank() || remoteUrl.isNotBlank()) &&
        token.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Ubuntu Server" else "Edit Ubuntu Server") },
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
                    label = { Text("Server Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = localUrl,
                    onValueChange = { localUrl = it },
                    label = { Text("Local Wi-Fi URL") },
                    placeholder = { Text("http://192.168.1.50:8000") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = remoteUrl,
                    onValueChange = { remoteUrl = it },
                    label = { Text("Remote Internet URL (optional)") },
                    placeholder = { Text("https://backup.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("Bearer API Token") },
                    placeholder = { Text("pb_...") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Generate a token on Ubuntu using: sudo photo-backup-admin create-token 'My Phone'",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = {
                    onSave(
                        ServerProfileEntity(
                            id = initial?.id ?: 0L,
                            name = name.trim(),
                            localUrl = localUrl.trim().trimEnd('/'),
                            remoteUrl = remoteUrl.trim().trimEnd('/'),
                            apiToken = token.trim(),
                            createdAtMs = initial?.createdAtMs ?: System.currentTimeMillis(),
                        )
                    )
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateDestinationDialog(
    serverName: String,
    onDismiss: () -> Unit,
    onCreate: (id: String, name: String, path: String, organizeBy: String) -> Unit,
) {
    var id by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("") }
    var organizeBy by remember { mutableStateOf("preserve_subpath") }
    var menuExpanded by remember { mutableStateOf(false) }

    val modes = listOf("preserve_subpath", "year_month", "year_month_day", "none")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Destination on $serverName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = id,
                    onValueChange = { id = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' } },
                    label = { Text("Destination ID (slug)") },
                    placeholder = { Text("receipts") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Display Name") },
                    placeholder = { Text("Work Receipts") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("Folder Path (relative or inside allowed_roots)") },
                    placeholder = { Text("receipts") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ExposedDropdownMenuBox(
                    expanded = menuExpanded,
                    onExpandedChange = { menuExpanded = it },
                ) {
                    OutlinedTextField(
                        value = organizeBy,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Folder Organization") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(menuExpanded) },
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        modes.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode) },
                                onClick = {
                                    organizeBy = mode
                                    menuExpanded = false
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = id.isNotBlank() && path.isNotBlank(),
                onClick = { onCreate(id, label.ifBlank { id }, path, organizeBy) },
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditDestinationDialog(
    serverName: String,
    destination: DestinationDto,
    onDismiss: () -> Unit,
    onSave: (name: String, path: String, organizeBy: String, enabled: Boolean) -> Unit,
) {
    var label by remember { mutableStateOf(destination.name) }
    var path by remember { mutableStateOf(destination.path) }
    var organizeBy by remember { mutableStateOf(destination.organizeBy) }
    var enabled by remember { mutableStateOf(destination.enabled) }
    var menuExpanded by remember { mutableStateOf(false) }

    val modes = listOf("preserve_subpath", "year_month", "year_month_day", "none")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit '${destination.id}' on $serverName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("Ubuntu Folder Path (inside allowed_roots)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ExposedDropdownMenuBox(
                    expanded = menuExpanded,
                    onExpandedChange = { menuExpanded = it },
                ) {
                    OutlinedTextField(
                        value = organizeBy,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Folder Organization") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(menuExpanded) },
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        modes.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode) },
                                onClick = {
                                    organizeBy = mode
                                    menuExpanded = false
                                },
                            )
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Enabled", modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            Button(
                enabled = label.isNotBlank() && path.isNotBlank(),
                onClick = { onSave(label.trim(), path.trim(), organizeBy, enabled) },
            ) {
                Text("Save Changes")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
