package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.autotag.AutoTagPredictionSet
import lt.ongsa.heliotrope.android.data.autotag.ResolvedAutoTagSuggestion
import lt.ongsa.heliotrope.android.data.autotag.VaultTagLookupIndex
import lt.ongsa.heliotrope.android.data.autotag.aggregateBatchSharedSuggestions
import lt.ongsa.heliotrope.android.data.autotag.resolveAutoTagSuggestions
import lt.ongsa.heliotrope.android.data.autotag.selectEvenlySpacedIndices
import lt.ongsa.heliotrope.android.data.repository.BatchImportTagDraft
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.ui.components.AutoTagSuggestionChip
import lt.ongsa.heliotrope.android.ui.components.ConfidenceSlider
import lt.ongsa.heliotrope.android.ui.components.TagEditorSection
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor

private const val BATCH_ADD_TAG_SAMPLE_BUDGET = 6

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatchAddTagsDialog(
  selectedShas: Set<String>,
  repository: VaultRepository,
  autoTagManager: AutoTagManager,
  onDismiss: () -> Unit,
  onConfirm: (List<TagEntity>) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val autoTagSettings by autoTagManager.preferences.settings.collectAsState()
  val activeTagger = remember(autoTagSettings.activeModelId, autoTagSettings.useGpu, autoTagSettings.gpuFp16) {
    autoTagManager.activeTagger(autoTagSettings)
  }

  var tags by remember { mutableStateOf<List<TagEntity>>(emptyList()) }
  var inputText by remember { mutableStateOf("") }
  var suggestions by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var isSubmitting by remember { mutableStateOf(false) }

  // Toggleable, zero-layout-shift shared auto-tag suggestions (always rendered BELOW TagEditorSection).
  var suggestEnabled by remember(autoTagSettings.batchAddTagSuggestionsEnabled) {
    mutableStateOf(autoTagSettings.batchAddTagSuggestionsEnabled)
  }
  var vaultLookup by remember {
    mutableStateOf(autoTagManager.getCachedVaultLookup() ?: VaultTagLookupIndex(emptyList()))
  }
  var alreadyOnAllKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
  var displayedPredictions by remember { mutableStateOf<List<AutoTagPredictionSet>>(emptyList()) }
  var pendingPredictions by remember { mutableStateOf<List<AutoTagPredictionSet>?>(null) }
  var uncachedRemainingShas by remember { mutableStateOf<List<String>>(emptyList()) }
  var isAnalyzing by remember { mutableStateOf(false) }
  var analyzedProgress by remember { mutableIntStateOf(0) }
  var analyzeTargetTotal by remember { mutableIntStateOf(0) }
  var analyzeJob by remember { mutableStateOf<Job?>(null) }

  DisposableEffect(Unit) {
    onDispose { analyzeJob?.cancel() }
  }

  fun launchAnalysis(
    targetShas: List<String>,
    existingPredictions: Map<String, AutoTagPredictionSet>,
    remainingAfterThisBatch: List<String>,
  ) {
    val tagger = activeTagger ?: return
    analyzeJob?.cancel()
    if (targetShas.isEmpty()) return
    isAnalyzing = true
    analyzedProgress = 0
    analyzeTargetTotal = targetShas.size
    analyzeJob = scope.launch {
      val combined = LinkedHashMap(existingPredictions)
      try {
        for ((idx, sha) in targetShas.withIndex()) {
          val detail = repository.getPostDetail(sha)
          if (detail != null) {
            val file = repository.mediaFileFor(detail.sha256, detail.extension)
            if (file.exists()) {
              val res = autoTagManager.queue.runOrGetCached(
                sha256 = sha,
                file = file,
                tagger = tagger,
                priority = 5,
              )
              res.getOrNull()?.let { combined[sha] = it }
            }
          }
          analyzedProgress = idx + 1
        }
        val finalList = combined.values.toList()
        // Zero layout shift: reveal once if empty; if cached chips are already visible, stage
        // behind an explicit Refresh button instead of jumping chips under the user's finger.
        if (displayedPredictions.isEmpty()) {
          displayedPredictions = finalList
          pendingPredictions = null
        } else if (finalList.size > displayedPredictions.size) {
          pendingPredictions = finalList
        }
        uncachedRemainingShas = remainingAfterThisBatch
      } catch (ce: CancellationException) {
        throw ce
      } finally {
        isAnalyzing = false
      }
    }
  }

  // Cache-first load + capped representative sample when enabled.
  LaunchedEffect(selectedShas, activeTagger?.modelId, suggestEnabled) {
    analyzeJob?.cancel()
    isAnalyzing = false
    pendingPredictions = null
    if (activeTagger == null || !suggestEnabled || selectedShas.isEmpty()) {
      displayedPredictions = emptyList()
      uncachedRemainingShas = emptyList()
      return@LaunchedEffect
    }

    vaultLookup = autoTagManager.getOrRefreshVaultLookup(repository, repository.revision.value)
    val existingSummary = repository.getTagsForPosts(selectedShas)
    alreadyOnAllKeys = existingSummary
      .filter { it.postCount >= selectedShas.size }
      .mapTo(HashSet()) { "id:${it.tag.id}" }

    val orderedShas = selectedShas.toList()
    val cachedMap = LinkedHashMap<String, AutoTagPredictionSet>()
    val uncached = ArrayList<String>()
    for (sha in orderedShas) {
      val cached = autoTagManager.queue.getCached(sha, activeTagger.modelId)
      if (cached != null) {
        cachedMap[sha] = cached
      } else {
        uncached.add(sha)
      }
    }

    // Freeze any warm cache hits immediately in 1 stable frame.
    displayedPredictions = cachedMap.values.toList()

    if (uncached.isNotEmpty()) {
      val sampleIndices = selectEvenlySpacedIndices(uncached.size, BATCH_ADD_TAG_SAMPLE_BUDGET)
      val sampleSet = sampleIndices.toHashSet()
      val sampleShas = sampleIndices.map { uncached[it] }
      val restShas = uncached.filterIndexed { idx, _ -> idx !in sampleSet }
      uncachedRemainingShas = restShas
      launchAnalysis(
        targetShas = sampleShas,
        existingPredictions = cachedMap,
        remainingAfterThisBatch = restShas,
      )
    } else {
      uncachedRemainingShas = emptyList()
    }
  }

  LaunchedEffect(inputText, tags) {
    val token = inputText.substringAfterLast(' ').trim()
    val chosenIds = tags.map { it.id }.toSet()
    suggestions = if (token.isNotEmpty()) {
      repository.suggestTags(token, limit = 12).filter { it.tag.id !in chosenIds }
    } else {
      emptyList()
    }
  }

  fun commitTyped(raw: String = inputText) {
    val parsed = parseTagInputs(raw)
    if (parsed.isEmpty()) return
    inputText = ""
    scope.launch {
      val resolved = parsed.map { repository.resolveOrCreateTag(it) }
      tags = (tags + resolved).distinctBy { it.id }
    }
  }

  val currentlySelectedKeys = remember(tags) { tags.mapTo(HashSet()) { "id:${it.id}" } }
  val sharedAutoSuggestions = remember(
    displayedPredictions,
    autoTagSettings,
    vaultLookup,
    alreadyOnAllKeys,
    currentlySelectedKeys,
  ) {
    aggregateBatchSharedSuggestions(
      predictionSets = displayedPredictions,
      settings = autoTagSettings,
      vaultLookup = vaultLookup,
      alreadyOnAllPostsKeys = alreadyOnAllKeys,
      currentlySelectedKeys = currentlySelectedKeys,
    )
  }

  val selectedCount = selectedShas.size
  val hasInput = tags.isNotEmpty() || parseTagInputs(inputText).isNotEmpty()
  val plural = if (selectedCount == 1) "post" else "posts"

  AlertDialog(
    onDismissRequest = { if (!isSubmitting) onDismiss() },
    title = { Text("Add tags to $selectedCount $plural") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 420.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Pinned at top so auto-tag loading below NEVER shifts typing or accepted chips!
        TagEditorSection(
          tags = tags,
          inputText = inputText,
          suggestions = suggestions,
          onInputChange = { next ->
            if (next.endsWith(" ") && !next.trimEnd().endsWith(":")) {
              commitTyped(next)
            } else {
              inputText = next
            }
          },
          onCommitInput = { commitTyped() },
          onSelectSuggestion = { chosen ->
            inputText = ""
            suggestions = emptyList()
            tags = (tags + chosen).distinctBy { it.id }
          },
          onRemoveTag = { t -> tags = tags.filterNot { it.id == t.id } },
        )

        if (activeTagger != null) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
              )
              Spacer(Modifier.width(6.dp))
              Text(
                text = if (!suggestEnabled) {
                  "Auto-suggestions off"
                } else if (displayedPredictions.isNotEmpty()) {
                  "Suggested (${displayedPredictions.size}/$selectedCount analyzed)"
                } else {
                  "Suggested · ${activeTagger.shortName}"
                },
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
              )
              pendingPredictions?.let { fresh ->
                Surface(
                  shape = RoundedCornerShape(999.dp),
                  color = MaterialTheme.colorScheme.primaryContainer,
                  modifier = Modifier.clickable {
                    displayedPredictions = fresh
                    pendingPredictions = null
                  },
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      imageVector = Icons.Default.Refresh,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.primary,
                      modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                      text = "Refresh (${fresh.size})",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.primary,
                    )
                  }
                }
                Spacer(Modifier.width(4.dp))
              }
              TextButton(
                onClick = {
                  if (suggestEnabled) {
                    analyzeJob?.cancel()
                    suggestEnabled = false
                  } else {
                    suggestEnabled = true
                  }
                },
              ) {
                Text(
                  text = if (suggestEnabled) "Hide" else "Suggest",
                  style = MaterialTheme.typography.labelSmall,
                )
              }
            }

            if (suggestEnabled) {
              if (isAnalyzing) {
                val activeRuntimeStatus = activeTagger.runtimeStatus.collectAsState().value
                val isPreparingModel = activeRuntimeStatus != null && activeRuntimeStatus != "Analyzing"
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                  Spacer(Modifier.width(8.dp))
                  Text(
                    text = if (isPreparingModel) {
                      activeRuntimeStatus
                    } else {
                      "Analyzing $analyzedProgress / $analyzeTargetTotal…"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                  )
                  TextButton(
                    onClick = {
                      analyzeJob?.cancel()
                      isAnalyzing = false
                    },
                  ) {
                    Text("Cancel", style = MaterialTheme.typography.labelSmall)
                  }
                }
              }

              if (sharedAutoSuggestions.isNotEmpty()) {
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  sharedAutoSuggestions.forEach { batchItem ->
                    AutoTagSuggestionChip(
                      suggestion = batchItem.suggestion,
                      badgeText = "${batchItem.matchCount}/${batchItem.analyzedCount}",
                      onTap = {
                        val s = batchItem.suggestion
                        scope.launch {
                          val entity = s.matchedTag
                            ?: repository.resolveOrCreateTag(ParsedTagInput(s.effectiveNamespace, s.effectiveName))
                          tags = (tags + entity).distinctBy { it.id }
                        }
                      },
                      onLongPress = {
                        autoTagManager.preferences.blockTag(batchItem.suggestion.rawName)
                      },
                    )
                  }
                }
              } else if (!isAnalyzing && displayedPredictions.isNotEmpty()) {
                Text(
                  text = "No recurring shared tags found across analyzed posts.",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }

              if (!isAnalyzing && uncachedRemainingShas.isNotEmpty()) {
                TextButton(
                  onClick = {
                    val existingMap = LinkedHashMap<String, AutoTagPredictionSet>()
                    for (sha in selectedShas) {
                      autoTagManager.queue.getCached(sha, activeTagger.modelId)?.let { existingMap[sha] = it }
                    }
                    val toRun = uncachedRemainingShas
                    launchAnalysis(
                      targetShas = toRun,
                      existingPredictions = existingMap,
                      remainingAfterThisBatch = emptyList(),
                    )
                  },
                ) {
                  Text(
                    text = "Analyze remaining ${uncachedRemainingShas.size} posts",
                    style = MaterialTheme.typography.labelSmall,
                  )
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        enabled = hasInput && !isSubmitting,
        onClick = {
          isSubmitting = true
          analyzeJob?.cancel()
          val pendingRaw = inputText
          scope.launch {
            val extra = parseTagInputs(pendingRaw).map { repository.resolveOrCreateTag(it) }
            val finalTags = (tags + extra).distinctBy { it.id }
            onConfirm(finalTags)
          }
        },
      ) {
        Text("Add")
      }
    },
    dismissButton = {
      TextButton(enabled = !isSubmitting, onClick = onDismiss) {
        Text("Cancel")
      }
    },
  )
}

private enum class BatchAutoTagStep {
  CONFIGURE,
  RUNNING,
  REVIEW,
}

private data class BatchAutoTagAggregate(
  val suggestion: ResolvedAutoTagSuggestion,
  val matchingPostShas: List<String>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatchAutoTagDialog(
  selectedShas: Set<String>,
  repository: VaultRepository,
  autoTagManager: AutoTagManager,
  onOpenAutoTagSettings: () -> Unit,
  onDismiss: () -> Unit,
  onApplied: (linksAdded: Int, postsTouched: Int) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val settings by autoTagManager.preferences.settings.collectAsState()
  val activeTagger = remember(settings.activeModelId, settings.useGpu, settings.gpuFp16) { autoTagManager.activeTagger(settings) }

  var step by remember { mutableStateOf(BatchAutoTagStep.CONFIGURE) }
  var threshold by remember { mutableFloatStateOf(maxOf(settings.suggestThreshold, 0.70f)) }
  var skipAlreadyTagged by remember { mutableStateOf(false) }

  var runProgress by remember { mutableIntStateOf(0) }
  var runTotal by remember { mutableIntStateOf(selectedShas.size) }
  var runJob by remember { mutableStateOf<Job?>(null) }

  var perPostResolved by remember { mutableStateOf<Map<String, List<ResolvedAutoTagSuggestion>>>(emptyMap()) }
  var aggregates by remember { mutableStateOf<List<BatchAutoTagAggregate>>(emptyList()) }
  var excludedTagKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
  var isApplying by remember { mutableStateOf(false) }

  DisposableEffect(Unit) {
    onDispose { runJob?.cancel() }
  }

  val count = selectedShas.size
  val plural = if (count == 1) "post" else "posts"

  AlertDialog(
    onDismissRequest = {
      if (!isApplying) {
        runJob?.cancel()
        onDismiss()
      }
    },
    title = {
      Text(
        when (step) {
          BatchAutoTagStep.CONFIGURE -> "Auto-tag $count $plural"
          BatchAutoTagStep.RUNNING -> "Analyzing $count $plural"
          BatchAutoTagStep.REVIEW -> "Review auto-tags"
        },
      )
    },
    text = {
      when {
        activeTagger == null -> {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = "No classifier model is active yet. Enable one in Settings → Classifier Models to auto-tag posts.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        step == BatchAutoTagStep.CONFIGURE -> {
          Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
              text = "Model: ${activeTagger.displayName}",
              style = MaterialTheme.typography.bodySmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "Each selected post gets its own predicted tags. You will review all predicted tags before anything is written.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text("Min confidence", style = MaterialTheme.typography.bodySmall)
                Text(
                  text = "${(threshold * 100f).roundToInt()}%",
                  style = MaterialTheme.typography.bodySmall,
                  fontFamily = FontFamily.Monospace,
                )
              }
              ConfidenceSlider(
                value = threshold.coerceIn(0.30f, 0.95f),
                valueRange = 0.30f..0.95f,
                steps = 12,
                onValueChange = { raw ->
                  threshold = ((raw * 20f).roundToInt() / 20f).coerceIn(0.30f, 0.95f)
                },
              )
            }
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier.clickable { skipAlreadyTagged = !skipAlreadyTagged },
            ) {
              Checkbox(checked = skipAlreadyTagged, onCheckedChange = { skipAlreadyTagged = it })
              Text("Skip posts that already have tags", style = MaterialTheme.typography.bodySmall)
            }
          }
        }

        step == BatchAutoTagStep.RUNNING -> {
          val activeRuntimeStatus = activeTagger.runtimeStatus.collectAsState().value
          val isPreparingModel = activeRuntimeStatus != null && activeRuntimeStatus != "Analyzing"
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
              text = if (isPreparingModel) {
                activeRuntimeStatus
              } else {
                "Processed $runProgress / $runTotal $plural…"
              },
              style = MaterialTheme.typography.bodyMedium,
            )
            if (isPreparingModel && runProgress == 0) {
              LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
              LinearProgressIndicator(
                progress = { if (runTotal > 0) runProgress.toFloat() / runTotal.toFloat() else 0f },
                modifier = Modifier.fillMaxWidth(),
              )
            }
          }
        }

        step == BatchAutoTagStep.REVIEW -> {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(max = 360.dp)
              .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            if (aggregates.isEmpty()) {
              Text(
                text = "No new tags predicted above ${(threshold * 100f).roundToInt()}%.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              Text(
                text = "Tap any tag to exclude it from this batch:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                aggregates.forEach { agg ->
                  val key = agg.suggestion.stableKey
                  val isExcluded = key in excludedTagKeys
                  val accent = if (isExcluded) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                  } else {
                    tagAccentColor(agg.suggestion.effectiveNamespace)
                  }
                  val container = if (isExcluded) {
                    MaterialTheme.colorScheme.surface
                  } else {
                    tagContainerColor(agg.suggestion.effectiveNamespace)
                  }

                  val inVault = agg.suggestion.isInVault
                  val borderColor = accent.copy(alpha = if (isExcluded) 0.35f else if (inVault) 0.65f else 0.5f)
                  val borderWidth = 0.75.dp
                  val useDashed = !inVault && !isExcluded
                  val dashedMod = if (useDashed) {
                    Modifier.drawWithContent {
                      drawContent()
                      val strokePx = borderWidth.toPx()
                      val halfStroke = strokePx / 2f
                      val radius = (size.height - strokePx).coerceAtLeast(0f) / 2f
                      drawRoundRect(
                        color = borderColor,
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size(
                          (size.width - strokePx).coerceAtLeast(0f),
                          (size.height - strokePx).coerceAtLeast(0f),
                        ),
                        cornerRadius = CornerRadius(radius, radius),
                        style = Stroke(
                          width = strokePx,
                          pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(4.dp.toPx(), 3.dp.toPx()),
                            0f,
                          ),
                        ),
                      )
                    }
                  } else {
                    Modifier
                  }

                  Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isExcluded || !inVault) MaterialTheme.colorScheme.surface else container,
                    border = if (useDashed) null else BorderStroke(borderWidth, borderColor),
                    modifier = dashedMod.clickable {
                      excludedTagKeys = if (isExcluded) excludedTagKeys - key else excludedTagKeys + key
                    },
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      if (!isExcluded) {
                        Icon(
                          imageVector = Icons.Default.Check,
                          contentDescription = null,
                          tint = accent,
                          modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                      }
                      Text(
                        text = agg.suggestion.displayText,
                        color = accent,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        textDecoration = if (isExcluded) TextDecoration.LineThrough else TextDecoration.None,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                      )
                      Spacer(Modifier.width(5.dp))
                      Text(
                        text = "${agg.matchingPostShas.size}",
                        color = accent.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false,
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      when {
        activeTagger == null -> {
          TextButton(
            onClick = {
              onDismiss()
              onOpenAutoTagSettings()
            },
          ) {
            Text("Open Settings")
          }
        }

        step == BatchAutoTagStep.CONFIGURE -> {
          TextButton(
            onClick = {
              step = BatchAutoTagStep.RUNNING
              runProgress = 0
              runTotal = selectedShas.size
              runJob = scope.launch {
                val lookup = VaultTagLookupIndex(repository.getAllTagsWithCounts(includeUnused = true))
                val resolvedMap = LinkedHashMap<String, List<ResolvedAutoTagSuggestion>>()
                val postShas = selectedShas.toList()
                runTotal = postShas.size

                for ((idx, sha) in postShas.withIndex()) {
                  val detail = repository.getPostDetail(sha)
                  if (detail != null && (!skipAlreadyTagged || detail.tags.isEmpty())) {
                    val file = repository.mediaFileFor(detail.sha256, detail.extension)
                    if (file.exists()) {
                      val res = autoTagManager.queue.runOrGetCached(
                        sha256 = sha,
                        file = file,
                        tagger = activeTagger,
                        priority = 10 + idx,
                      )
                      res.getOrNull()?.let { predSet ->
                        val existingKeys = detail.tags.mapTo(HashSet()) { "id:${it.id}" }
                        val resolved = resolveAutoTagSuggestions(
                          predictionSet = predSet,
                          settings = settings,
                          vaultLookup = lookup,
                          threshold = threshold,
                          excludedTagKeys = existingKeys,
                        )
                        if (resolved.isNotEmpty()) {
                          resolvedMap[sha] = resolved
                        }
                      }
                    }
                  }
                  runProgress = idx + 1
                }

                val exemplarByKey = LinkedHashMap<String, ResolvedAutoTagSuggestion>()
                val shasByKey = LinkedHashMap<String, MutableList<String>>()
                for ((sha, list) in resolvedMap) {
                  for (item in list) {
                    exemplarByKey.putIfAbsent(item.stableKey, item)
                    shasByKey.getOrPut(item.stableKey) { ArrayList() }.add(sha)
                  }
                }

                perPostResolved = resolvedMap
                aggregates = exemplarByKey.entries
                  .map { (key, item) -> BatchAutoTagAggregate(item, shasByKey[key].orEmpty()) }
                  .sortedWith(
                    compareByDescending<BatchAutoTagAggregate> { it.matchingPostShas.size }
                      .thenBy { it.suggestion.effectiveNamespace.sortOrder }
                      .thenByDescending { it.suggestion.confidence },
                  )
                excludedTagKeys = emptySet()
                step = BatchAutoTagStep.REVIEW
              }
            },
          ) {
            Text("Run")
          }
        }

        step == BatchAutoTagStep.RUNNING -> Unit

        step == BatchAutoTagStep.REVIEW -> {
          val remainingByPost = perPostResolved.mapValues { (_, list) ->
            list.filterNot { it.stableKey in excludedTagKeys }
          }.filterValues { it.isNotEmpty() }
          val totalLinks = remainingByPost.values.sumOf { it.size }
          TextButton(
            enabled = totalLinks > 0 && !isApplying,
            onClick = {
              isApplying = true
              scope.launch {
                val draftMap = remainingByPost.mapValues { (_, list) ->
                  list.map { s ->
                    if (s.matchedTag != null) {
                      BatchImportTagDraft.Existing(s.matchedTag)
                    } else {
                      BatchImportTagDraft.Pending(ParsedTagInput(s.effectiveNamespace, s.effectiveName))
                    }
                  }
                }
                val added = repository.batchAddPostTags(draftMap)
                onApplied(added, draftMap.size)
              }
            },
          ) {
            Text(if (totalLinks > 0) "Apply ($totalLinks)" else "Apply")
          }
        }
      }
    },
    dismissButton = {
      TextButton(
        enabled = !isApplying,
        onClick = {
          runJob?.cancel()
          onDismiss()
        },
      ) {
        Text("Cancel")
      }
    },
  )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BatchRemoveTagsDialog(
  selectedShas: Set<String>,
  repository: VaultRepository,
  onDismiss: () -> Unit,
  onConfirm: (Set<String>) -> Unit,
) {
  var availableTags by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var isLoaded by remember { mutableStateOf(false) }
  var filterText by remember { mutableStateOf("") }
  var markedForRemoval by remember { mutableStateOf<Set<String>>(emptySet()) }

  LaunchedEffect(selectedShas) {
    availableTags = repository.getTagsForPosts(selectedShas)
    isLoaded = true
  }

  val filteredTags = remember(availableTags, filterText) {
    val needle = filterText.trim().lowercase()
    if (needle.isEmpty()) {
      availableTags
    } else {
      availableTags.filter { entry ->
        entry.tag.name.contains(needle) ||
          entry.tag.displayText.contains(needle) ||
          entry.tag.aliases.any { it.contains(needle) }
      }
    }
  }

  val count = selectedShas.size
  val plural = if (count == 1) "post" else "posts"

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Remove tags from $count $plural") },
    text = {
      Column(modifier = Modifier.fillMaxWidth()) {
        if (isLoaded && availableTags.isEmpty()) {
          Text(
            text = "None of the selected $plural have any tags.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          if (availableTags.size > 8) {
            OutlinedTextField(
              value = filterText,
              onValueChange = { filterText = it },
              modifier = Modifier.fillMaxWidth(),
              singleLine = true,
              placeholder = { Text("Filter tags...") },
              leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
              trailingIcon = {
                if (filterText.isNotEmpty()) {
                  IconButton(onClick = { filterText = "" }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear")
                  }
                }
              },
            )
            Spacer(Modifier.height(10.dp))
          }

          Text(
            text = "Tap tags to mark for removal:",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(Modifier.height(8.dp))

          FlowRow(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(max = 280.dp)
              .verticalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            filteredTags.forEach { entry ->
              val tag = entry.tag
              val isMarked = tag.id in markedForRemoval
              val accent = if (isMarked) MaterialTheme.colorScheme.error else tagAccentColor(tag.namespace)
              val container = if (isMarked) {
                MaterialTheme.colorScheme.errorContainer
              } else {
                tagContainerColor(tag.namespace)
              }

              Surface(
                modifier = Modifier.clickable {
                  markedForRemoval = if (isMarked) {
                    markedForRemoval - tag.id
                  } else {
                    markedForRemoval + tag.id
                  }
                },
                shape = RoundedCornerShape(999.dp),
                color = container,
                border = BorderStroke(if (isMarked) 2.dp else 1.dp, accent.copy(alpha = if (isMarked) 0.9f else 0.6f)),
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = tag.displayText,
                    color = accent,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (isMarked) TextDecoration.LineThrough else TextDecoration.None,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                  Spacer(Modifier.width(5.dp))
                  Text(
                    text = "${entry.postCount}",
                    color = accent.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                  )
                  if (isMarked) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                      imageVector = Icons.Default.Close,
                      contentDescription = "Marked for removal",
                      tint = accent,
                      modifier = Modifier.size(14.dp),
                    )
                  }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        enabled = markedForRemoval.isNotEmpty(),
        onClick = { onConfirm(markedForRemoval) },
      ) {
        Text(
          text = if (markedForRemoval.isEmpty()) "Remove" else "Remove (${markedForRemoval.size})",
          color = if (markedForRemoval.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel")
      }
    },
  )
}

@Composable
fun BatchDeleteConfirmDialog(
  selectedCount: Int,
  onDismiss: () -> Unit,
  onConfirm: () -> Unit,
) {
  val plural = if (selectedCount == 1) "post" else "posts"
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Delete $selectedCount $plural?") },
    text = {
      Text(
        "This writes delete tombstones to the op-log and removes the local media files and cached thumbnails from the vault.",
      )
    },
    confirmButton = {
      TextButton(onClick = onConfirm) {
        Text("Delete", color = MaterialTheme.colorScheme.error)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel")
      }
    },
  )
}
