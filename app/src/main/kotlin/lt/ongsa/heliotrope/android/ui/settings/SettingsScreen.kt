package lt.ongsa.heliotrope.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.prefs.AppPreferences
import lt.ongsa.heliotrope.android.data.prefs.SearchEditorStyle
import lt.ongsa.heliotrope.android.data.prefs.SharePostSaveAction
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.ui.components.HeliotropeTopAppBar
import lt.ongsa.heliotrope.android.ui.components.SettingsInfoRow
import lt.ongsa.heliotrope.android.ui.components.SettingsRow
import lt.ongsa.heliotrope.android.ui.components.SettingsSection
import lt.ongsa.heliotrope.android.ui.components.SettingsSectionDivider
import lt.ongsa.heliotrope.android.ui.components.formatByteSize
import lt.ongsa.heliotrope.android.ui.theme.TactileSegmentedButton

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
  val searchEditorStyle by appPreferences.searchEditorStyle.collectAsState()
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
      HeliotropeTopAppBar(
        title = { Text("Settings") },
        scrollBehavior = scrollBehavior,
        onBack = onBack,
      )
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

        SettingsSectionDivider(startIndent = 52.dp)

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

      // Search
      SettingsSection(title = "Search") {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = "Search editor layout",
            style = MaterialTheme.typography.bodyMedium,
          )
          Text(
            text = "Choose between the full-screen editor with a 2-row keyboard suggestion strip or the Material 3 vertical suggestion list.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SearchEditorStyle.entries.forEachIndexed { index, style ->
              TactileSegmentedButton(
                selected = searchEditorStyle == style,
                onClick = { appPreferences.setSearchEditorStyle(style) },
                shape = SegmentedButtonDefaults.itemShape(
                  index = index,
                  count = SearchEditorStyle.entries.size,
                ),
              ) {
                Text(style.label, style = MaterialTheme.typography.labelMedium)
              }
            }
          }
        }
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
            TactileSegmentedButton(
              selected = sharePostSaveAction == SharePostSaveAction.OPEN_IN_APP,
              onClick = { appPreferences.setSharePostSaveAction(SharePostSaveAction.OPEN_IN_APP) },
              shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            ) {
              Text("Open in app", style = MaterialTheme.typography.labelMedium)
            }
            TactileSegmentedButton(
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
            SettingsInfoRow("Device ID", s.deviceId)
            SettingsInfoRow("Applied Op-Log Events", s.opCount.toString())
            SettingsInfoRow(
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
private fun SettingsNavRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  onClick: () -> Unit,
) {
  SettingsRow(
    title = title,
    subtitle = subtitle,
    onClick = onClick,
    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
    leadingSpacing = 16.dp,
    trailingSpacing = 8.dp,
    subtitleSpacing = 2.dp,
    leading = {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(22.dp),
      )
    },
    trailing = {
      Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
      )
    },
  )
}
