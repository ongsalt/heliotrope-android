package lt.ongsa.heliotrope.android.ui.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.prefs.AppPreferences
import lt.ongsa.heliotrope.android.data.prefs.SharePostSaveAction
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.ui.components.formatByteSize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
  repository: VaultRepository,
  sourceExtractors: SourceExtractorRegistry,
  appPreferences: AppPreferences,
  autoTagManager: AutoTagManager,
  onBack: () -> Unit,
  onOpenTags: () -> Unit,
  onOpenVaultPortability: () -> Unit,
  onOpenAutoTagSettings: () -> Unit,
) {
  val revision by repository.revision.collectAsState()
  val sharePostSaveAction by appPreferences.sharePostSaveAction.collectAsState()
  val autoTagSettings by autoTagManager.preferences.settings.collectAsState()
  val autoTagCatalog by autoTagManager.catalog.collectAsState()
  var stats by remember { mutableStateOf<VaultStats?>(null) }

  LaunchedEffect(revision) {
    stats = repository.getStats()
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
          title = { Text("Settings") },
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
          top = 12.dp,
          end = 16.dp,
          bottom = innerPadding.calculateBottomPadding() + 20.dp,
        ),
      verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
      // Library & Vault
      SettingsSection(title = "Library & Vault") {
        val tagSubtitle = stats?.let {
          val noun = if (it.tagCount == 1) "tag" else "tags"
          "${it.tagCount} $noun · Browse, rename, alias & merge"
        } ?: "Browse, rename, alias & merge"

        SettingsNavRow(
          icon = Icons.AutoMirrored.Filled.Label,
          title = "Tags",
          subtitle = tagSubtitle,
          onClick = onOpenTags,
        )

        HorizontalDivider(
          modifier = Modifier.padding(start = 52.dp),
          color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
        )

        val portabilitySubtitle = stats?.let {
          val noun = if (it.postCount == 1) "post" else "posts"
          "${it.postCount} $noun · ${formatByteSize(it.totalMediaBytes)} · Backup & maintenance"
        } ?: "Backup, merge & index maintenance"

        SettingsNavRow(
          icon = Icons.Default.FolderZip,
          title = "Import & Export",
          subtitle = portabilitySubtitle,
          onClick = onOpenVaultPortability,
        )
      }

      // Auto-Tagging & Models
      SettingsSection(title = "Auto-Tagging") {
        val activeModel = autoTagCatalog.firstOrNull { it.id == autoTagSettings.activeModelId }
        val autoTagSubtitle = if (activeModel != null) {
          "${activeModel.displayName} · ${autoTagSettings.mode.label}"
        } else {
          "Off · Tap to enable classifier & thresholds"
        }
        SettingsNavRow(
          icon = Icons.Default.AutoAwesome,
          title = "Classifier Models & Auto-Tagging",
          subtitle = autoTagSubtitle,
          onClick = onOpenAutoTagSettings,
        )
      }

      // Import Behavior
      SettingsSection(title = "Import Behavior") {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = "After saving from Share Sheet",
            style = MaterialTheme.typography.bodyMedium,
          )
          Text(
            text = "Choose whether saving shared images opens the post in Heliotrope or returns you directly to the app you shared from.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
              selected = sharePostSaveAction == SharePostSaveAction.OPEN_IN_APP,
              onClick = { appPreferences.setSharePostSaveAction(SharePostSaveAction.OPEN_IN_APP) },
              shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            ) {
              Text("Open in app", style = MaterialTheme.typography.labelMedium)
            }
            SegmentedButton(
              selected = sharePostSaveAction == SharePostSaveAction.RETURN_TO_CALLER,
              onClick = { appPreferences.setSharePostSaveAction(SharePostSaveAction.RETURN_TO_CALLER) },
              shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            ) {
              Text("Return to app", style = MaterialTheme.typography.labelMedium)
            }
          }
        }
      }

      // Diagnostics footer
      stats?.let { s ->
        SettingsSection(title = "Vault Info") {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            InfoRow("Device ID", s.deviceId)
            InfoRow("Applied Op-Log Events", s.opCount.toString())
            InfoRow(
              "Remote Extractors",
              sourceExtractors.extractors.joinToString(", ") { it.displayName },
            )
          }
        }
      }

      Spacer(Modifier.height(4.dp))
    }
  }
}

@Composable
private fun SettingsSection(
  title: String,
  content: @Composable () -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
      text = title,
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.primary,
      modifier = Modifier.padding(horizontal = 4.dp),
    )
    Surface(
      shape = RoundedCornerShape(12.dp),
      color = MaterialTheme.colorScheme.surfaceVariant,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        content()
      }
    }
  }
}

@Composable
private fun SettingsNavRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.primary,
      modifier = Modifier.size(22.dp),
    )
    Spacer(Modifier.width(16.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
      )
      Spacer(Modifier.height(2.dp))
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Spacer(Modifier.width(8.dp))
    Icon(
      imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.size(20.dp),
    )
  }
}

@Composable
private fun InfoRow(label: String, value: String) {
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
