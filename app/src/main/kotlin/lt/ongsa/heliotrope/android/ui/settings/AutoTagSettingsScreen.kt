package lt.ongsa.heliotrope.android.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.autotag.AutoTagMode
import lt.ongsa.heliotrope.android.data.autotag.ModelPackImportProgress
import lt.ongsa.heliotrope.android.data.autotag.PredictionCacheStats
import lt.ongsa.heliotrope.android.ui.components.ConfidenceSlider
import lt.ongsa.heliotrope.android.ui.components.formatByteSize

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AutoTagSettingsScreen(
  autoTagManager: AutoTagManager,
  onBack: () -> Unit,
) {
  val prefs = autoTagManager.preferences
  val settings by prefs.settings.collectAsState()
  val diagnostics by prefs.diagnostics.collectAsState()
  val catalog by autoTagManager.catalog.collectAsState()
  val installedPacks by autoTagManager.installedPacks.collectAsState()
  val scope = rememberCoroutineScope()
  var cacheStats by remember { mutableStateOf<PredictionCacheStats?>(null) }
  var blockInput by remember { mutableStateOf("") }
  var clearedNotice by remember { mutableStateOf<String?>(null) }
  var scanNotice by remember { mutableStateOf<String?>(null) }
  var importError by remember { mutableStateOf<String?>(null) }
  var importProgress by remember { mutableStateOf<ModelPackImportProgress?>(null) }

  val folderPicker = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocumentTree(),
  ) { treeUri ->
    if (treeUri == null) return@rememberLauncherForActivityResult
    scanNotice = null
    importError = null
    importProgress = ModelPackImportProgress("Reading folder...", 0L, -1L)
    scope.launch {
      val result = runCatching {
        withContext(Dispatchers.IO) {
          autoTagManager.importPackFromFolderUri(treeUri) { progress ->
            importProgress = progress
          }
        }
      }
      importProgress = null
      result.fold(
        onSuccess = { pack ->
          scanNotice = "Imported ${pack.manifest.displayName} (${formatByteSize(pack.totalBytes)})."
        },
        onFailure = { err ->
          importError = err.message ?: "Failed to import model folder"
        },
      )
    }
  }

  val zipPicker = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenDocument(),
  ) { zipUri ->
    if (zipUri == null) return@rememberLauncherForActivityResult
    scanNotice = null
    importError = null
    importProgress = ModelPackImportProgress("Opening archive...", 0L, -1L)
    scope.launch {
      val result = runCatching {
        withContext(Dispatchers.IO) {
          autoTagManager.importPackFromZipUri(zipUri) { progress ->
            importProgress = progress
          }
        }
      }
      importProgress = null
      result.fold(
        onSuccess = { pack ->
          scanNotice = "Imported ${pack.manifest.displayName} (${formatByteSize(pack.totalBytes)})."
        },
        onFailure = { err ->
          importError = err.message ?: "Failed to import model archive"
        },
      )
    }
  }

  LaunchedEffect(Unit) {
    withContext(Dispatchers.IO) { autoTagManager.refreshInstalledPacks() }
  }

  LaunchedEffect(diagnostics) {
    cacheStats = autoTagManager.predictionCache.stats()
  }

  fun commitBlockTag() {
    val clean = blockInput.trim()
    if (clean.isEmpty()) return
    clean.split(Regex("[\\s,]+")).forEach { prefs.blockTag(it) }
    blockInput = ""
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
          title = { Text("Classifier Models") },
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
        .imePadding()
        .verticalScroll(rememberScrollState())
        .padding(
          start = 16.dp,
          top = 12.dp,
          end = 16.dp,
          bottom = innerPadding.calculateBottomPadding() + 20.dp,
        ),
      verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
      // Model selection catalog
      AutoTagSection(title = "Active Classifier") {
        ModelRadioRow(
          title = "Off",
          subtitle = "Disable automatic tag suggestions",
          selected = settings.activeModelId == null,
          enabled = true,
          onSelect = { autoTagManager.selectActiveModel(null) },
        )

        catalog.forEach { model ->
          HorizontalDivider(
            modifier = Modifier.padding(start = 52.dp),
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
          )
          val installed = autoTagManager.isModelInstalled(model.id)
          val isLocalPack = model.id in installedPacks
          ModelRadioRow(
            title = model.displayName,
            subtitle = "${model.sizeLabel} · ${model.description}",
            selected = settings.activeModelId == model.id,
            enabled = installed,
            onSelect = { if (installed) autoTagManager.selectActiveModel(model.id) },
            onDelete = if (isLocalPack) {
              {
                scope.launch {
                  withContext(Dispatchers.IO) { autoTagManager.deleteInstalledPack(model.id) }
                  scanNotice = "Removed ${model.shortName}."
                }
              }
            } else {
              null
            },
          )
        }

        HorizontalDivider(
          color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
        )
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          val isImporting = importProgress != null
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Button(
              onClick = { folderPicker.launch(null) },
              enabled = !isImporting,
              modifier = Modifier.weight(1f),
            ) {
              Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
              Spacer(Modifier.width(6.dp))
              Text("Import Folder", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
              onClick = {
                zipPicker.launch(
                  arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                )
              },
              enabled = !isImporting,
              modifier = Modifier.weight(1f),
            ) {
              Icon(Icons.Default.FolderZip, contentDescription = null, modifier = Modifier.size(17.dp))
              Spacer(Modifier.width(6.dp))
              Text("Import .zip", style = MaterialTheme.typography.labelMedium)
            }
          }

          importProgress?.let { progress ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              if (progress.totalBytes > 0L) {
                LinearProgressIndicator(
                  progress = { (progress.copiedBytes.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f) },
                  modifier = Modifier.fillMaxWidth(),
                )
              } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
              }
              Text(
                text = buildString {
                  append(progress.stage)
                  if (progress.copiedBytes > 0L) {
                    append(" · ")
                    append(formatByteSize(progress.copiedBytes))
                    if (progress.totalBytes > 0L) {
                      append(" / ")
                      append(formatByteSize(progress.totalBytes))
                    }
                  }
                },
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = "Pack needs manifest.json, model.tflite & tags.csv",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.weight(1f),
            )
            TextButton(
              enabled = !isImporting,
              onClick = {
                importError = null
                scope.launch {
                  val found = withContext(Dispatchers.IO) { autoTagManager.refreshInstalledPacks() }
                  scanNotice = "Found $found local LiteRT model pack${if (found == 1) "" else "s"}."
                }
              },
            ) {
              Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
              Spacer(Modifier.width(4.dp))
              Text("Rescan", style = MaterialTheme.typography.labelSmall)
            }
          }

          scanNotice?.let { msg ->
            Text(
              text = msg,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
          importError?.let { msg ->
            Text(
              text = msg,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.error,
            )
          }
        }
        SectionDivider()
        ToggleRow(
          title = "Use GPU acceleration",
          subtitle = "Run classifier on GPU (OpenCL); disable to force CPU",
          checked = settings.useGpu,
          onCheckedChange = autoTagManager::setUseGpu,
        )
        if (settings.useGpu) {
          SectionDivider()
          ToggleRow(
            title = "Use FP16 GPU precision",
            subtitle = "Faster GPU inference, but may reduce accuracy on some models (default: FP32)",
            checked = settings.gpuFp16,
            onCheckedChange = autoTagManager::setGpuFp16,
          )
        }
      }

      // Behavior & thresholds
      AutoTagSection(title = "Behavior & Thresholds") {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text("Auto-tag mode", style = MaterialTheme.typography.bodyMedium)
          SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            AutoTagMode.entries.forEachIndexed { idx, mode ->
              SegmentedButton(
                selected = settings.mode == mode,
                onClick = { prefs.setMode(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = idx, count = AutoTagMode.entries.size),
              ) {
                Text(mode.label, style = MaterialTheme.typography.labelSmall)
              }
            }
          }
          Text(
            text = when (settings.mode) {
              AutoTagMode.SUGGEST_ONLY -> "Suggestions appear in the tray for 1-tap approval. Nothing is added automatically."
              AutoTagMode.AUTO_ACCEPT -> "High-confidence tags are added automatically with a ✦ badge; lower confidence tags stay in the tray."
              AutoTagMode.MANUAL -> "Classifier only runs when you explicitly tap Auto-tag."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          Column {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text("Suggestion threshold", style = MaterialTheme.typography.bodySmall)
              Text(
                text = "${(settings.suggestThreshold * 100f).roundToInt()}%",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
              )
            }
            ConfidenceSlider(
              value = settings.suggestThreshold.coerceIn(0.25f, 0.95f),
              valueRange = 0.25f..0.95f,
              steps = 13,
              onValueChange = { raw ->
                prefs.setSuggestThreshold(((raw * 20f).roundToInt() / 20f).coerceIn(0.25f, 0.95f))
              },
            )
          }

          if (settings.mode == AutoTagMode.AUTO_ACCEPT) {
            Column {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text("Auto-accept threshold", style = MaterialTheme.typography.bodySmall)
                Text(
                  text = "${(settings.autoAcceptThreshold * 100f).roundToInt()}%",
                  style = MaterialTheme.typography.bodySmall,
                  fontFamily = FontFamily.Monospace,
                )
              }
              ConfidenceSlider(
                value = settings.autoAcceptThreshold.coerceIn(0.50f, 0.95f),
                valueRange = 0.50f..0.95f,
                steps = 8,
                onValueChange = { raw ->
                  prefs.setAutoAcceptThreshold(((raw * 20f).roundToInt() / 20f).coerceIn(0.50f, 0.95f))
                },
              )
            }
          }
        }
      }

      // Categories & Matching
      AutoTagSection(title = "Categories") {
        ToggleRow(
          title = "Artist tags",
          subtitle = "Include artist: predictions",
          checked = settings.includeArtist,
          onCheckedChange = prefs::setIncludeArtist,
        )
        SectionDivider()
        ToggleRow(
          title = "Character tags",
          subtitle = "Include character: predictions",
          checked = settings.includeCharacter,
          onCheckedChange = prefs::setIncludeCharacter,
        )
        SectionDivider()
        ToggleRow(
          title = "Copyright tags",
          subtitle = "Include copyright: / series predictions",
          checked = settings.includeCopyright,
          onCheckedChange = prefs::setIncludeCopyright,
        )
        SectionDivider()
        ToggleRow(
          title = "General tags",
          subtitle = "Include descriptive visual tags",
          checked = settings.includeGeneral,
          onCheckedChange = prefs::setIncludeGeneral,
        )
        SectionDivider()
        ToggleRow(
          title = "Rating & meta tags",
          subtitle = "Include rating / highres predictions under meta:",
          checked = settings.includeRatingAsMeta,
          onCheckedChange = prefs::setIncludeRatingAsMeta,
        )
      }
      
      AutoTagSection(title = "Matching") {
        SectionDivider()
        ToggleRow(
          title = "Match vault aliases",
          subtitle = "Resolve predictions to your existing vault tags & aliases",
          checked = settings.matchVaultAliases,
          onCheckedChange = prefs::setMatchVaultAliases,
        )
        SectionDivider()
        ToggleRow(
          title = "Auto-suggest in batch Add Tag",
          subtitle = "Show cached & sampled shared suggestions when adding tags to multiple posts",
          checked = settings.batchAddTagSuggestionsEnabled,
          onCheckedChange = prefs::setBatchAddTagSuggestionsEnabled,
        )
      }

      // Blocked ML tags
      AutoTagSection(title = "Blocked ML Tags") {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = "Tags listed here are never suggested or auto-accepted by the classifier (you can also long-press any suggestion chip and choose \"Never suggest\").",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          OutlinedTextField(
            value = blockInput,
            onValueChange = { blockInput = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("e.g. 1girl, solo, highres", style = MaterialTheme.typography.bodySmall) },
            trailingIcon = {
              if (blockInput.isNotBlank()) {
                IconButton(onClick = ::commitBlockTag) {
                  Icon(Icons.Default.Add, contentDescription = "Block tag")
                }
              }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commitBlockTag() }),
          )
          if (settings.blockedTags.isEmpty()) {
            Text(
              text = "No blocked tags.",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          } else {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              settings.blockedTags.sorted().forEach { tag ->
                Surface(
                  shape = RoundedCornerShape(999.dp),
                  color = MaterialTheme.colorScheme.surface,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = tag,
                      style = MaterialTheme.typography.labelMedium,
                      fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.width(5.dp))
                    Icon(
                      imageVector = Icons.Default.Close,
                      contentDescription = "Unblock $tag",
                      modifier = Modifier
                        .size(14.dp)
                        .clickable { prefs.unblockTag(tag) },
                    )
                  }
                }
              }
            }
          }
        }
      }

      // Diagnostics & Cache
      AutoTagSection(title = "Diagnostics & Cache") {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          diagnostics?.let { diag ->
            DiagRow("Last Model", diag.modelId)
            DiagRow("Last Backend", diag.backend.label)
            DiagRow("Last Latency", "${diag.lastInferenceTimeMs} ms")
          }
          cacheStats?.let { cs ->
            DiagRow("Prediction Cache", "${cs.fileCount} files · ${formatByteSize(cs.totalBytes)}")
          }
          clearedNotice?.let { msg ->
            Text(
              text = msg,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
          OutlinedButton(
            onClick = {
              val removed = autoTagManager.predictionCache.clearAll()
              cacheStats = autoTagManager.predictionCache.stats()
              clearedNotice = "Cleared $removed cached prediction file${if (removed == 1) "" else "s"}."
            },
            modifier = Modifier.fillMaxWidth(),
          ) {
            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Clear Prediction Cache")
          }
        }
      }

      Spacer(Modifier.height(4.dp))
    }
  }
}

@Composable
private fun AutoTagSection(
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
private fun SectionDivider() {
  HorizontalDivider(
    modifier = Modifier.padding(start = 14.dp),
    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f),
  )
}

@Composable
private fun ModelRadioRow(
  title: String,
  subtitle: String,
  selected: Boolean,
  enabled: Boolean,
  onSelect: () -> Unit,
  onDelete: (() -> Unit)? = null,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .then(if (enabled) Modifier.clickable(onClick = onSelect) else Modifier)
      .padding(horizontal = 10.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(
      selected = selected,
      onClick = onSelect,
      enabled = enabled,
    )
    Spacer(Modifier.width(8.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.bodyLarge,
        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    if (onDelete != null) {
      IconButton(onClick = onDelete) {
        Icon(
          imageVector = Icons.Default.DeleteOutline,
          contentDescription = "Remove $title",
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun ToggleRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clickable { onCheckedChange(!checked) }
      .padding(horizontal = 14.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(text = title, style = MaterialTheme.typography.bodyMedium)
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Spacer(Modifier.width(12.dp))
    Switch(checked = checked, onCheckedChange = onCheckedChange)
  }
}

@Composable
private fun DiagRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall,
      fontFamily = FontFamily.Monospace,
    )
  }
}
