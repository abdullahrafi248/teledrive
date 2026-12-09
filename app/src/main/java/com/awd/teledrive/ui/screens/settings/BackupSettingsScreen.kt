package com.awd.teledrive.ui.screens.settings

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.work.WorkInfo
import com.awd.teledrive.R
import com.awd.teledrive.ui.theme.TeledriveTheme
import java.io.File
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsScreen(
    onBack: () -> Unit,
    viewModel: BackupViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val selectedFolders by viewModel.backupFolders.collectAsState()
    val isAutoBackupEnabled by viewModel.isAutoBackupEnabled.collectAsState()
    val isWifiOnly by viewModel.isBackupWifiOnly.collectAsState()
    val history by viewModel.backupHistory.collectAsState()
    val availableFolders = remember { mutableStateListOf<String>() }
    val workInfoList by viewModel.backupWorkInfo.collectAsState()

    val activeWorkInfo = workInfoList.firstOrNull { it.state == WorkInfo.State.RUNNING }
        ?: workInfoList.firstOrNull { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }

    val backupStartedMsg = stringResource(R.string.backup_started)

    LaunchedEffect(workInfoList) {
        viewModel.refreshBackupHistory()
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            try {
                context.contentResolver.takePersistableUriPermission(
                    it,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                val path = it.path?.let { raw ->
                    if (raw.contains("primary:")) {
                        "/storage/emulated/0/${raw.substringAfter("primary:")}"
                    } else null
                }
                if (path != null) {
                    viewModel.addCustomBackupFolder(path)
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.err_folder_path),
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: SecurityException) {
                Toast.makeText(context, "Folder permission was not granted", Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(selectedFolders) {
        val folders = mutableSetOf<String>()
        val projection = arrayOf(android.provider.MediaStore.Images.Media.DATA)
        context.contentResolver.query(
            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            val dataIndex = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.DATA)
            while (cursor.moveToNext()) {
                val path = cursor.getString(dataIndex)
                File(path).parent?.let { folders.add(it) }
            }
        }
        folders.addAll(selectedFolders)
        availableFolders.clear()
        availableFolders.addAll(folders.sorted())
    }

    BackupSettingsContent(
        availableFolders = availableFolders,
        selectedFolders = selectedFolders,
        isAutoBackupEnabled = isAutoBackupEnabled,
        isWifiOnly = isWifiOnly,
        workInfo = activeWorkInfo,
        history = history,
        onBack = onBack,
        onToggleAutoBackup = viewModel::setAutoBackupEnabled,
        onToggleWifiOnly = viewModel::setBackupWifiOnly,
        onToggleFolder = viewModel::toggleBackupFolder,
        onTriggerBackup = {
            viewModel.triggerManualBackup()
            Toast.makeText(context, backupStartedMsg, Toast.LENGTH_SHORT).show()
        },
        onPickCustomFolder = { folderPickerLauncher.launch(null) }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSettingsContent(
    availableFolders: List<String>,
    selectedFolders: List<String>,
    isAutoBackupEnabled: Boolean,
    isWifiOnly: Boolean,
    workInfo: WorkInfo?,
    history: List<String>,
    onBack: () -> Unit,
    onToggleAutoBackup: (Boolean) -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onToggleFolder: (String) -> Unit,
    onTriggerBackup: () -> Unit,
    onPickCustomFolder: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val progress = workInfo?.progress?.getFloat("progress", 0f)?.coerceIn(0f, 1f) ?: 0f
    val current = workInfo?.progress?.getInt("current", 0) ?: 0
    val total = workInfo?.progress?.getInt("total", 0) ?: 0
    val uploaded = workInfo?.progress?.getInt("uploaded", 0) ?: 0
    val failed = workInfo?.progress?.getInt("failed", 0) ?: 0
    val fileName = workInfo?.progress?.getString("fileName").orEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Smart Backup", fontWeight = FontWeight.SemiBold) },
                modifier = Modifier.statusBarsPadding(),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cancel)
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(26.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.primaryContainer)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    listOf(colors.primaryContainer, colors.secondaryContainer)
                                )
                            )
                            .padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(colors.surface.copy(alpha = 0.72f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.CloudUpload, null, tint = colors.primary, modifier = Modifier.size(30.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Your files, safely backed up", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Runs in the background when your selected network is available. No charging required.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onPrimaryContainer
                            )
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Automatic backup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (isAutoBackupEnabled) "Enabled · checks periodically in background" else "Paused · your existing cloud files are unchanged",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                            }
                            Switch(checked = isAutoBackupEnabled, onCheckedChange = onToggleAutoBackup)
                        }
                        HorizontalDivider(color = colors.outlineVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Wi-Fi only", style = MaterialTheme.typography.bodyLarge)
                                Text("Turn off to allow mobile data", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                            Switch(checked = isWifiOnly, onCheckedChange = onToggleWifiOnly)
                        }
                    }
                }
            }

            if (workInfo != null) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer)
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Backup activity", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text(
                                    when (workInfo.state) {
                                        WorkInfo.State.RUNNING -> "Running"
                                        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Waiting"
                                        WorkInfo.State.SUCCEEDED -> "Completed"
                                        WorkInfo.State.FAILED -> "Failed"
                                        WorkInfo.State.CANCELLED -> "Stopped"
                                    },
                                    color = colors.primary,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                            if (workInfo.state == WorkInfo.State.RUNNING || workInfo.state == WorkInfo.State.ENQUEUED) {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    if (total > 0) "$current of $total files · $uploaded uploaded · $failed failed" else "Preparing and scanning selected folders…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                if (fileName.isNotBlank()) {
                                    Text(fileName, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Backup folders", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("${selectedFolders.size} folders selected", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = onPickCustomFolder) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add folder")
                    }
                }
            }

            if (availableFolders.isEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer)) {
                        Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Folder, null, tint = colors.primary, modifier = Modifier.size(34.dp))
                            Spacer(Modifier.height(8.dp))
                            Text("No folders found", fontWeight = FontWeight.SemiBold)
                            Text("Add a folder to choose what gets backed up.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                }
            } else {
                items(availableFolders, key = { it }) { folderPath ->
                    val selected = folderPath in selectedFolders
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onToggleFolder(folderPath) },
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected) colors.secondaryContainer.copy(alpha = 0.65f) else colors.surfaceContainer
                        )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Folder, null, tint = if (selected) colors.primary else colors.onSurfaceVariant)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(folderPath.substringAfterLast('/'), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(folderPath, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Checkbox(checked = selected, onCheckedChange = { onToggleFolder(folderPath) })
                        }
                    }
                }
            }

            if (selectedFolders.isNotEmpty()) {
                item {
                    Button(
                        onClick = onTriggerBackup,
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(Icons.Default.CloudUpload, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Back up now", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (history.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.History, null, tint = colors.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Recent activity", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
                items(history.take(8)) { entry ->
                    val parts = entry.split("|", limit = 3)
                    val status = parts.getOrNull(1).orEmpty()
                    val detail = parts.getOrNull(2).orEmpty()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.CheckCircle, null, tint = if (status == "Uploaded" || status == "Completed") colors.primary else colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(status, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(
                            parts.firstOrNull()?.toLongOrNull()?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun BackupSettingsPreview() {
    TeledriveTheme {
        BackupSettingsContent(
            availableFolders = listOf("/storage/emulated/0/DCIM", "/storage/emulated/0/Pictures"),
            selectedFolders = listOf("/storage/emulated/0/DCIM"),
            isAutoBackupEnabled = true,
            isWifiOnly = true,
            workInfo = null,
            history = emptyList(),
            onBack = {},
            onToggleAutoBackup = {},
            onToggleWifiOnly = {},
            onToggleFolder = {},
            onTriggerBackup = {},
            onPickCustomFolder = {}
        )
    }
}
