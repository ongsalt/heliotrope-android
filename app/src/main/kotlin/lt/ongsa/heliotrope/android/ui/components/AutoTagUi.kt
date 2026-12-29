package lt.ongsa.heliotrope.android.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.autotag.AutoTagJobState
import lt.ongsa.heliotrope.android.data.autotag.ResolvedAutoTagSuggestion
import lt.ongsa.heliotrope.android.data.autotag.selectBalancedInitialSuggestions
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.ui.theme.TactileFilterChip
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.theme.TactileTextButton
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor

private const val INITIAL_INLINE_SUGGESTION_LIMIT = 12
private const val QUICK_ACCEPT_CONFIDENCE = 0.80f

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutoTagSuggestionsTray(
  jobState: AutoTagJobState,
  modelShortName: String?,
  runtimeStatus: String? = null,
  suggestions: List<ResolvedAutoTagSuggestion>,
  threshold: Float,
  vaultOnly: Boolean,
  repository: VaultRepository,
  onThresholdChange: (Float) -> Unit,
  onVaultOnlyChange: (Boolean) -> Unit,
  onRunAutoTag: (forceRefresh: Boolean) -> Unit,
  onAcceptSuggestion: (ResolvedAutoTagSuggestion) -> Unit,
  onAcceptWithNamespace: (ResolvedAutoTagSuggestion, TagNamespace) -> Unit,
  onAcceptMappedTag: (ResolvedAutoTagSuggestion, TagEntity) -> Unit,
  onAcceptMany: (List<ResolvedAutoTagSuggestion>) -> Unit,
  onDismissSuggestion: (ResolvedAutoTagSuggestion) -> Unit,
  onBlockTag: (String) -> Unit,
  onOpenSetup: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
  idleDisabledMessage: String? = null,
  idleDisabledShowProgress: Boolean = false,
) {
  val scope = rememberCoroutineScope()
  var isExpanded by remember { mutableStateOf(true) }
  var showControls by remember { mutableStateOf(false) }
  var showAllChips by remember { mutableStateOf(false) }
  var actionTarget by remember { mutableStateOf<ResolvedAutoTagSuggestion?>(null) }

  Surface(
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    modifier = modifier.fillMaxWidth(),
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      when (jobState) {
        is AutoTagJobState.Unavailable -> {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .then(if (onOpenSetup != null) Modifier.clickable(onClick = onOpenSetup) else Modifier)
              .heightIn(min = 44.dp)
              .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp),
              )
            }
            Spacer(Modifier.width(8.dp))
            Text(
              text = "No classifier active · Tap to set up",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            if (onOpenSetup != null) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
              )
            }
          }
        }

        is AutoTagJobState.Idle -> {
          val isDisabled = idleDisabledMessage != null
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .then(if (!isDisabled) Modifier.clickable { onRunAutoTag(false) } else Modifier)
              .heightIn(min = 44.dp)
              .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
              if (isDisabled && idleDisabledShowProgress) {
                CircularProgressIndicator(
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(15.dp),
                )
              } else {
                Icon(
                  imageVector = Icons.Default.AutoAwesome,
                  contentDescription = null,
                  tint = if (isDisabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                  } else {
                    MaterialTheme.colorScheme.primary
                  },
                  modifier = Modifier.size(17.dp),
                )
              }
            }
            Spacer(Modifier.width(8.dp))
            Text(
              text = idleDisabledMessage ?: if (modelShortName != null) {
                "Tap to suggest tags · $modelShortName"
              } else {
                "Tap to suggest tags"
              },
              style = MaterialTheme.typography.labelMedium,
              color = if (isDisabled) {
                MaterialTheme.colorScheme.onSurfaceVariant
              } else {
                MaterialTheme.colorScheme.onSurface
              },
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            if (!isDisabled) {
              Spacer(Modifier.width(8.dp))
              Text(
                text = "Suggest",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp),
              )
            }
          }
        }

        is AutoTagJobState.Queued, is AutoTagJobState.Running -> {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 44.dp)
              .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
              CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
              )
            }
            Spacer(Modifier.width(8.dp))
            Text(
              text = buildString {
                val label = if (jobState is AutoTagJobState.Queued) "Queued" else (runtimeStatus ?: "Analyzing")
                append(label)
                if (modelShortName != null) append(" · $modelShortName")
              },
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        is AutoTagJobState.Failed -> {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable { onRunAutoTag(true) }
              .heightIn(min = 44.dp)
              .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(17.dp),
              )
            }
            Spacer(Modifier.width(8.dp))
            Text(
              text = "Auto-tag failed: ${jobState.message}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
              text = "Retry",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.padding(horizontal = 4.dp),
            )
          }
        }

        is AutoTagJobState.Ready -> {
          val highConfCutoff = maxOf(threshold, QUICK_ACCEPT_CONFIDENCE)
          val highConfItems = suggestions.filter { it.confidence >= highConfCutoff }
          val quickAcceptTargets = if (highConfItems.isNotEmpty()) highConfItems else suggestions

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable { isExpanded = !isExpanded }
              .heightIn(min = 44.dp)
              .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
              Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp),
              )
            }
            Spacer(Modifier.width(8.dp))
            Text(
              text = buildString {
                append(modelShortName ?: "Auto-tag")
                if (!isExpanded && suggestions.isNotEmpty()) {
                  append(" (${suggestions.size})")
                }
              },
              style = MaterialTheme.typography.labelMedium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            if (isExpanded && quickAcceptTargets.isNotEmpty()) {
              val label = if (highConfItems.isNotEmpty()) {
                "Accept ≥${(highConfCutoff * 100).roundToInt()}% (${highConfItems.size})"
              } else {
                "Accept all (${suggestions.size})"
              }
              Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                  .clip(RoundedCornerShape(999.dp))
                  .clickable { onAcceptMany(quickAcceptTargets) },
              ) {
                Row(
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp),
                  )
                  Spacer(Modifier.width(4.dp))
                  Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                  )
                }
              }
              Spacer(Modifier.width(2.dp))
            }
            if (isExpanded) {
              TactileIconButton(
                onClick = { showControls = !showControls },
                modifier = Modifier.size(28.dp),
              ) {
                Icon(
                  imageVector = Icons.Default.Tune,
                  contentDescription = "Adjust threshold",
                  tint = if (showControls) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(16.dp),
                )
              }
              TactileIconButton(
                onClick = { onRunAutoTag(true) },
                modifier = Modifier.size(28.dp),
              ) {
                Icon(
                  imageVector = Icons.Default.Refresh,
                  contentDescription = "Re-run auto-tag",
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(16.dp),
                )
              }
            }
            TactileIconButton(
              onClick = { isExpanded = !isExpanded },
              modifier = Modifier.size(28.dp),
            ) {
              Icon(
                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (isExpanded) "Collapse suggestions" else "Expand suggestions",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
              )
            }
          }

          AnimatedVisibility(visible = isExpanded) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            ) {
              AnimatedVisibility(visible = showControls) {
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                  ) {
                    Text(
                      text = "Min confidence: ${(threshold * 100).roundToInt()}%",
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = FontFamily.Monospace,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TactileFilterChip(
                      selected = vaultOnly,
                      onClick = { onVaultOnlyChange(!vaultOnly) },
                      label = { Text("Vault tags only", style = MaterialTheme.typography.labelSmall) },
                    )
                  }
                  ConfidenceSlider(
                    value = threshold.coerceIn(0.25f, 0.95f),
                    valueRange = 0.25f..0.95f,
                    steps = 13,
                    onValueChange = { raw ->
                      val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(0.25f, 0.95f)
                      onThresholdChange(snapped)
                    },
                  )
                }
              }

              if (suggestions.isEmpty()) {
                Text(
                  text = "No remaining suggestions ≥ ${(threshold * 100).roundToInt()}%.",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              } else {
                val visible = if (showAllChips) {
                  suggestions
                } else {
                  selectBalancedInitialSuggestions(suggestions, INITIAL_INLINE_SUGGESTION_LIMIT)
                }
                val hiddenCount = (suggestions.size - visible.size).coerceAtLeast(0)
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  visible.forEach { item ->
                    AutoTagSuggestionChip(
                      suggestion = item,
                      onTap = { onAcceptSuggestion(item) },
                      onLongPress = { actionTarget = item },
                    )
                  }
                  if (hiddenCount > 0) {
                    Surface(
                      shape = RoundedCornerShape(999.dp),
                      color = MaterialTheme.colorScheme.surface,
                      border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                      modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { showAllChips = true },
                    ) {
                      Text(
                        text = "Show $hiddenCount more ▾",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                      )
                    }
                  } else if (showAllChips && suggestions.size > INITIAL_INLINE_SUGGESTION_LIMIT) {
                    Surface(
                      shape = RoundedCornerShape(999.dp),
                      color = MaterialTheme.colorScheme.surface,
                      border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                      modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { showAllChips = false },
                    ) {
                      Text(
                        text = "Show less ▴",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                      )
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  actionTarget?.let { target ->
    AutoTagSuggestionActionDialog(
      suggestion = target,
      repository = repository,
      onDismiss = { actionTarget = null },
      onAcceptWithNamespace = { ns ->
        actionTarget = null
        onAcceptWithNamespace(target, ns)
      },
      onMapToExisting = { tag, saveAlias ->
        actionTarget = null
        if (saveAlias && target.rawName != tag.name && target.rawName !in tag.aliases) {
          scope.launch {
            repository.updateTag(
              tagId = tag.id,
              newNamespace = tag.namespace,
              rawNewName = tag.name,
              rawNewAliases = tag.aliases + target.rawName,
            )
          }
        }
        onAcceptMappedTag(target, tag)
      },
      onDismissForImage = {
        actionTarget = null
        onDismissSuggestion(target)
      },
      onNeverSuggest = {
        actionTarget = null
        onBlockTag(target.rawName)
      },
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfidenceSlider(
  value: Float,
  valueRange: ClosedFloatingPointRange<Float>,
  steps: Int,
  onValueChange: (Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
  val sliderState = remember(valueRange, steps) {
    SliderState(clamped, steps, valueRange)
  }
  if (kotlin.math.abs(sliderState.value - clamped) > 1e-4f) {
    sliderState.value = clamped
  }
  Slider(
    state = sliderState,
    onValueChange = { next ->
      sliderState.value = next
      onValueChange(next)
    },
    modifier = modifier,
  )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AutoTagSuggestionChip(
  suggestion: ResolvedAutoTagSuggestion,
  onTap: () -> Unit,
  onLongPress: () -> Unit,
  badgeText: String? = null,
  modifier: Modifier = Modifier,
) {
  val haptic = LocalHapticFeedback.current
  val accent = tagAccentColor(suggestion.effectiveNamespace)
  val inVault = suggestion.isInVault
  val pct = (suggestion.confidence * 100f).roundToInt()

  val borderColor = if (inVault) accent.copy(alpha = 0.65f) else accent.copy(alpha = 0.5f)
  val borderWidth = 0.75.dp
  val dashedBorderModifier = if (!inVault) {
    Modifier.dashedPillBorder(color = borderColor, strokeWidth = borderWidth)
  } else {
    Modifier
  }

  Surface(
    modifier = modifier
      .clip(RoundedCornerShape(999.dp))
      .then(dashedBorderModifier)
      .combinedClickable(
        onClick = onTap,
        onLongClick = {
          haptic.performHapticFeedback(HapticFeedbackType.LongPress)
          onLongPress()
        },
      ),
    shape = RoundedCornerShape(999.dp),
    color = if (inVault) tagContainerColor(suggestion.effectiveNamespace) else MaterialTheme.colorScheme.surface,
    border = if (inVault) BorderStroke(borderWidth, borderColor) else null,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (inVault) {
        Box(
          modifier = Modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(accent),
        )
        Spacer(Modifier.width(5.dp))
      } else {
        Text(
          text = "+",
          color = accent.copy(alpha = 0.85f),
          style = MaterialTheme.typography.labelMedium,
          fontFamily = FontFamily.Monospace,
          fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.width(3.dp))
      }
      Text(
        text = suggestion.displayText,
        color = accent,
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f, fill = false),
      )
      Spacer(Modifier.width(5.dp))
      Text(
        text = badgeText ?: buildString {
          append("$pct%")
          if (inVault && suggestion.matchedPostCount > 0) {
            append(" · ${suggestion.matchedPostCount}")
          }
        },
        color = accent.copy(alpha = 0.72f),
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        maxLines = 1,
        softWrap = false,
      )
    }
  }
}

@Composable
private fun AutoTagSuggestionActionDialog(
  suggestion: ResolvedAutoTagSuggestion,
  repository: VaultRepository,
  onDismiss: () -> Unit,
  onAcceptWithNamespace: (TagNamespace) -> Unit,
  onMapToExisting: (TagEntity, saveAsAlias: Boolean) -> Unit,
  onDismissForImage: () -> Unit,
  onNeverSuggest: () -> Unit,
) {
  var searchQuery by remember { mutableStateOf("") }
  var searchResults by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var saveAsAlias by remember { mutableStateOf(true) }

  LaunchedEffect(searchQuery) {
    val q = searchQuery.trim()
    searchResults = if (q.isNotEmpty()) {
      repository.suggestTags(q, limit = 6)
    } else {
      emptyList()
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Column {
        Text(suggestion.displayText, fontFamily = FontFamily.Monospace)
        Text(
          text = buildString {
            append("Raw: ${suggestion.rawName} · ${(suggestion.confidence * 100f).roundToInt()}%")
            if (suggestion.matchedViaAlias != null) {
              append(" (via alias ${suggestion.matchedViaAlias})")
            }
          },
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 380.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text("Accept with namespace", style = MaterialTheme.typography.labelMedium)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          TagNamespace.entries.forEach { ns ->
            val accent = tagAccentColor(ns)
            Surface(
              shape = RoundedCornerShape(999.dp),
              color = tagContainerColor(ns),
              border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
              modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable { onAcceptWithNamespace(ns) },
            ) {
              Text(
                text = ns.label,
                color = accent,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
              )
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        Text("Map to existing vault tag", style = MaterialTheme.typography.labelMedium)
        OutlinedTextField(
          value = searchQuery,
          onValueChange = { searchQuery = it },
          modifier = Modifier.fillMaxWidth(),
          singleLine = true,
          placeholder = { Text("Search existing tag...", style = MaterialTheme.typography.bodySmall) },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
          trailingIcon = {
            if (searchQuery.isNotEmpty()) {
              TactileIconButton(onClick = { searchQuery = "" }) {
                Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
              }
            }
          },
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.clickable { saveAsAlias = !saveAsAlias },
        ) {
          Checkbox(checked = saveAsAlias, onCheckedChange = { saveAsAlias = it })
          Text(
            text = "Save \"${suggestion.rawName}\" as alias for future auto-matching",
            style = MaterialTheme.typography.bodySmall,
          )
        }
        searchResults.forEach { item ->
          val accent = tagAccentColor(item.tag.namespace)
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(8.dp))
              .clickable { onMapToExisting(item.tag, saveAsAlias) },
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Box(
                modifier = Modifier
                  .size(8.dp)
                  .clip(CircleShape)
                  .background(accent),
              )
              Spacer(Modifier.width(8.dp))
              Text(
                text = item.tag.displayText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f),
              )
              Text(
                text = item.postCount.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          TactileTextButton(
            onClick = onDismissForImage,
            modifier = Modifier.weight(1f),
          ) {
            Text("Dismiss")
          }
          TactileTextButton(
            onClick = onNeverSuggest,
            modifier = Modifier.weight(1f),
          ) {
            Icon(
              imageVector = Icons.Default.Block,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text("Never suggest", color = MaterialTheme.colorScheme.error)
          }
        }
      }
    },
    confirmButton = {
      TactileTextButton(onClick = onDismiss) {
        Text("Close")
      }
    },
  )
}
