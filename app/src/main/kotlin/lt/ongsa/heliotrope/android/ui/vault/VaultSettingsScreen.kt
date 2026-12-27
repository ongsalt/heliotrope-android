package lt.ongsa.heliotrope.android.ui.vault

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.SafPortabilityBridge
import lt.ongsa.heliotrope.android.data.storage.ThumbnailCacheStats
import lt.ongsa.heliotrope.android.data.storage.ThumbnailStore
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.ui.components.LocalVaultImageCache
import lt.ongsa.heliotrope.android.ui.components.formatByteSize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultSettingsScreen(
  repository: VaultRepository,
  safPortability: SafPortabilityBridge,
  sourceExtractors: SourceExtractorRegistry,
  thumbnailStore: ThumbnailStore,
  onBack: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  val imageCache = LocalVaultImageCache.current
  val revision by repository.revision.collectAsState()
  var stats by remember { mutableStateOf<VaultStats?>(null) }
  var thumbStats by remember { mutableStateOf<ThumbnailCacheStats?>(null) }
  var isBusy by remember { mutableStateOf(false) }
  var resultMessage by remember { mutableStateOf<String?>(null) }
  var isError by remember { mutableStateOf(false) }

  suspend fun refreshStats() {
    stats = repository.getStats()
    thumbStats = thumbnailStore.stats()
  }

  LaunchedEffect(revision) {
    refreshStats()
  }

  fun runJob(label: String, block: suspend () -> String) {
    scope.launch {
      isBusy = true
      isError = false
      resultMessage = "$label..."
      try {
        resultMessage = block()
        refreshStats()
      } catch (e: Exception) {
        isError = true
        resultMessage = "$label failed: ${e.message ?: e::class.java.simpleName}"
      } finally {
        isBusy = false
      }
    }
  }

  val exportZipLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("application/zip"),
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    runJob("Exporting ZIP") {
      val res = safPortability.exportZipToUri(uri)
      "Exported ${res.postCount} post(s), ${res.mediaFilesWritten} blob(s), and ${res.opLogFilesWritten} op-log file(s) (+ snapshot.json)."
    }
  }

  val exportFolderLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocumentTree(),
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    runJob("Exporting folder") {
      val res = safPortability.exportFolderToTreeUri(uri)
      "Exported ${res.postCount} post(s), ${res.mediaFilesWritten} blob(s), and ${res.opLogFilesWritten} op-log file(s) to folder."
    }
  }

  val importZipLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    runJob("Importing ZIP") {
      val res = safPortability.importZipFromUri(uri)
      repository.notifyExternalMutation()
      "Merged ${res.opsMerged} op(s), added ${res.blobsAdded} blob(s), skipped ${res.blobsSkippedDuplicate} duplicate(s), corrupted ${res.blobsCorrupted}. Vault now has ${res.totalPostsAfterImport} post(s)."
    }
  }

  val importFolderLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocumentTree(),
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    runJob("Importing folder") {
      val res = safPortability.importFolderFromTreeUri(uri)
      repository.notifyExternalMutation()
      "Merged ${res.opsMerged} op(s), added ${res.blobsAdded} blob(s), skipped ${res.blobsSkippedDuplicate} duplicate(s), corrupted ${res.blobsCorrupted}. Vault now has ${res.totalPostsAfterImport} post(s)."
    }
  }

  val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      Column {
        TopAppBar(
          scrollBehavior = scrollBehavior,
          colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
          ),
          navigationIcon = {
            IconButton(onClick = onBack) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          },
          title = { Text("Import & Export") },
        )
        HorizontalDivider(
          color = MaterialTheme.colorScheme.outline.copy(
            alpha = 0.24f * scrollBehavior.state.overlappedFraction,
          ),
        )
      }
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(top = innerPadding.calculateTopPadding())
        .verticalScroll(rememberScrollState())
        .padding(
          start = 16.dp,
          top = 16.dp,
          end = 16.dp,
          bottom = innerPadding.calculateBottomPadding() + 16.dp,
        ),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      // Vault status card
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier.padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text("Private Vault Status", style = MaterialTheme.typography.titleSmall)
          val s = stats
          if (s != null) {
            StatRow("Active Posts", s.postCount.toString())
            StatRow("Unique Tags", s.tagCount.toString())
            StatRow("Media Storage", formatByteSize(s.totalMediaBytes))
            thumbStats?.let { ts ->
              StatRow("Thumbnail Cache", "${ts.fileCount} files · ${formatByteSize(ts.totalBytes)}")
            }
            StatRow("Applied Op-Log Events", s.opCount.toString())
            StatRow("Device ID", s.deviceId)
            StatRow(
              "Remote Extractors",
              sourceExtractors.extractors.joinToString(", ") { it.displayName },
            )
          }
        }
      }

      resultMessage?.let { msg ->
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = if (isError) {
            MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
          } else {
            MaterialTheme.colorScheme.primaryContainer
          },
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (isBusy) {
              CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              Spacer(Modifier.width(10.dp))
            }
            Text(msg, style = MaterialTheme.typography.bodySmall)
          }
        }
      }

      // Export section
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Export Portable Backup", style = MaterialTheme.typography.titleSmall)
        Text(
          text = "Exports vault.json, flat snapshot.json (for migration to any toolkit), append-only ops/*.jsonl (for lossless merge/sync), and content-addressed media blobs.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
          onClick = {
            exportZipLauncher.launch("heliotrope-vault-${LocalDate.now()}.zip")
          },
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("Export Vault (.zip)")
        }
        OutlinedButton(
          onClick = { exportFolderLauncher.launch(null) },
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("Export Vault to Folder")
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

      // Import / Merge section
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Import / Merge Vault", style = MaterialTheme.typography.titleSmall)
        Text(
          text = "Verifies SHA-256 hashes of all incoming media and deterministically merges ops/*.jsonl (or snapshot.json) without clobbering existing data.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
          onClick = { importZipLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Default.Unarchive, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("Import / Merge from .zip")
        }
        OutlinedButton(
          onClick = { importFolderLauncher.launch(null) },
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("Import / Merge from Folder")
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))

      // Maintenance
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Index Maintenance", style = MaterialTheme.typography.titleSmall)
        Text(
          text = "SQLite is a purely derived index. Rebuilding drops all tables and replays every event from ops/*.jsonl.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
          onClick = {
            runJob("Rebuilding SQLite index") {
              val replayed = repository.rebuildIndexFromOpLog()
              "Rebuilt SQLite index from $replayed op-log event(s)."
            }
          },
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("Rebuild Index from Op-Log")
        }
        OutlinedButton(
          onClick = {
            runJob("Clearing thumbnail cache") {
              val cleared = thumbnailStore.clearAll()
              imageCache.evictAll()
              "Cleared $cleared cached thumbnail(s). Thumbnails will regenerate automatically on demand."
            }
          },
          enabled = !isBusy,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("Clear Thumbnail Cache")
        }
      }

      Spacer(Modifier.height(16.dp))
    }
  }
}

@Composable
private fun StatRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.width(12.dp))
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall,
      fontFamily = FontFamily.Monospace,
    )
  }
}
