package com.supaspeed.pro.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.supaspeed.pro.data.download.DownloadRepository
import com.supaspeed.pro.ui.components.EmptyState
import com.supaspeed.pro.ui.components.VyroConfirmSheet
import com.supaspeed.pro.ui.theme.VyroBackground
import com.supaspeed.pro.ui.theme.VyroError
import com.supaspeed.pro.ui.theme.VyroMuted
import com.supaspeed.pro.ui.theme.VyroRed
import com.supaspeed.pro.ui.theme.VyroSurface
import com.supaspeed.pro.ui.theme.VyroText
import java.io.File

/**
 * Trash: deleted downloads are moved here instead of being erased, so they
 * can be restored or deleted forever. Backed by the real .trash folder
 * inside the download directory. The "Empty trash" confirmation is a
 * VyroConfirmSheet — no system AlertDialog remains in this file.
 */
@Composable
fun TrashScreen() {
    val context = LocalContext.current
    val repository = remember { DownloadRepository.get(context.applicationContext) }
    var files by remember { mutableStateOf(repository.listTrashFiles()) }
    var confirmEmpty by remember { mutableStateOf(false) }

    fun refresh() {
        files = repository.listTrashFiles()
    }

    Column(
        modifier = Modifier.fillMaxSize().background(VyroBackground).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Trash", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = VyroText)
                Text(
                    "${files.size} deleted file${if (files.size == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodyMedium, color = VyroMuted,
                )
            }
            if (files.isNotEmpty()) {
                TextButton(onClick = { confirmEmpty = true }) {
                    Text("Empty trash", color = VyroError)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (files.isEmpty()) {
            EmptyState("Trash is empty", "Deleted downloads will appear here so you can restore them.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(files, key = { it.name }) { file ->
                    TrashRow(
                        file = file,
                        onRestore = {
                            repository.restoreTrash(file.name)
                            refresh()
                        },
                        onDeleteForever = {
                            repository.deleteTrashForever(file.name)
                            refresh()
                        },
                    )
                }
            }
        }
    }

    if (confirmEmpty) {
        VyroConfirmSheet(
            title = "Empty trash?",
            body = "All ${files.size} file(s) will be permanently deleted.",
            confirmText = "Delete all",
            dismissText = "Cancel",
            onConfirm = {
                repository.emptyTrash()
                confirmEmpty = false
                refresh()
            },
            onDismiss = { confirmEmpty = false },
        )
    }
}

@Composable
private fun TrashRow(
    file: File,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = VyroSurface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleSmall, color = VyroText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    DownloadsViewModel.formatSize(file.length()),
                    style = MaterialTheme.typography.bodySmall, color = VyroMuted,
                )
            }
            IconButton(onClick = onRestore, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.Restore, contentDescription = "Restore", tint = VyroRed)
            }
            IconButton(onClick = onDeleteForever, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.DeleteForever, contentDescription = "Delete forever", tint = VyroError)
            }
        }
    }
}
