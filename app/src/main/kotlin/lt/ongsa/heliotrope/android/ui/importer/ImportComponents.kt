package lt.ongsa.heliotrope.android.ui.importer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import java.io.File
import lt.ongsa.heliotrope.android.data.repository.ImportDuplicateAction
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.ui.components.AboveOrBelowFieldPositionProvider
import lt.ongsa.heliotrope.android.ui.components.BooruTagChip
import lt.ongsa.heliotrope.android.ui.components.LocalFileImage
import lt.ongsa.heliotrope.android.ui.components.LocalThumbnailImage
import lt.ongsa.heliotrope.android.ui.components.TagSuggestionsDropdown
import lt.ongsa.heliotrope.android.ui.components.formatByteSize
import lt.ongsa.heliotrope.android.ui.theme.TagMetaColor
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor

@Composable
fun ImportHeroPreviewCard(
  item: StagedItemState,
  indexLabel: String?,
  showIncludeToggle: Boolean,
  maxPreviewHeight: Dp,
  onToggleSelected: () -> Unit,
  onRemove: () -> Unit,
  onRetryDownload: () -> Unit,
  onInspectFullscreen: (File) -> Unit,
  modifier: Modifier = Modifier,
) {
  val ready = item.readyMedia
  Surface(
    shape = RoundedCornerShape(12.dp),
    color = Color.Black,
    border = BorderStroke(
      width = if (item.selected) 1.5.dp else 1.dp,
      color = if (item.selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
      } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
      },
    ),
    modifier = modifier
      .fillMaxWidth()
      .height(maxPreviewHeight),
  ) {
    Box(modifier = Modifier.fillMaxSize()) {
      when (val media = item.media) {
        is StagedMediaState.Downloading -> {
          Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(28.dp),
              strokeWidth = 2.5.dp,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "Downloading ${item.originLabel ?: "image"}...",
              style = MaterialTheme.typography.bodySmall,
              color = Color.White.copy(alpha = 0.85f),
            )
          }
        }

        is StagedMediaState.Failed -> {
          Column(
            modifier = Modifier
              .align(Alignment.Center)
              .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector = Icons.Default.ErrorOutline,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(28.dp),
            )
            Text(
              text = media.error,
              style = MaterialTheme.typography.bodySmall,
              color = Color.White.copy(alpha = 0.9f),
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            OutlinedButton(onClick = onRetryDownload) {
              Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Retry download")
            }
          }
        }

        is StagedMediaState.Ready -> {
          // No platform RippleDrawable on preview tap that opens fullscreen overlay.
          LocalFileImage(
            file = media.localFile,
            maxDimensionPx = 1400,
            contentDescription = media.originalFilename,
            contentScale = ContentScale.Fit,
            modifier = Modifier
              .fillMaxSize()
              .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { onInspectFullscreen(media.localFile) },
              ),
          )
        }
      }

      // Top-start overlay: optional batch index + Include toggle
      Row(
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (indexLabel != null) {
          Surface(
            color = Color.Black.copy(alpha = 0.68f),
            shape = RoundedCornerShape(999.dp),
          ) {
            Text(
              text = indexLabel,
              style = MaterialTheme.typography.labelSmall,
              fontFamily = FontFamily.Monospace,
              color = Color.White,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
          }
        }
        if (showIncludeToggle && item.media !is StagedMediaState.Failed) {
          Surface(
            color = if (item.selected) {
              MaterialTheme.colorScheme.primary.copy(alpha = 0.92f)
            } else {
              Color.Black.copy(alpha = 0.68f)
            },
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(
              1.dp,
              if (item.selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.5f),
            ),
            modifier = Modifier.clickable(onClick = onToggleSelected),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              if (item.selected) {
                Icon(
                  imageVector = Icons.Default.Check,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onPrimary,
                  modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(4.dp))
              }
              Text(
                text = if (item.selected) "Included" else "Skipped",
                style = MaterialTheme.typography.labelSmall,
                color = if (item.selected) MaterialTheme.colorScheme.onPrimary else Color.White,
              )
            }
          }
        }
      }

      // Top-end overlay: fullscreen button + remove button
      Row(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        if (ready != null) {
          IconButton(
            onClick = { onInspectFullscreen(ready.localFile) },
            modifier = Modifier
              .size(30.dp)
              .clip(CircleShape)
              .background(Color.Black.copy(alpha = 0.65f)),
          ) {
            Icon(
              imageVector = Icons.Default.Fullscreen,
              contentDescription = "Inspect fullscreen",
              tint = Color.White,
              modifier = Modifier.size(18.dp),
            )
          }
        }
        IconButton(
          onClick = onRemove,
          modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.65f)),
        ) {
          Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Remove image",
            tint = Color.White,
            modifier = Modifier.size(16.dp),
          )
        }
      }

      // Bottom-start overlay: dimensions + format + size pill
      if (ready != null) {
        Surface(
          color = Color.Black.copy(alpha = 0.68f),
          shape = RoundedCornerShape(6.dp),
          modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(8.dp),
        ) {
          Text(
            text = "${ready.width}×${ready.height} · ${ready.ext.uppercase()} · ${formatByteSize(ready.fileSize)}",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
          )
        }
      }
    }
  }
}

@Composable
fun ImportFilmstripBar(
  items: List<StagedItemState>,
  activeIndex: Int,
  onSelectActive: (Int) -> Unit,
  onToggleSelected: (String) -> Unit,
  onSelectAll: () -> Unit,
  onSelectOnlyActive: () -> Unit,
  onAddMore: () -> Unit,
) {
  val listState = rememberLazyListState()
  LaunchedEffect(activeIndex, items.size) {
    if (activeIndex in items.indices) {
      listState.animateScrollToItem(activeIndex)
    }
  }

  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    LazyRow(
      state = listState,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      contentPadding = PaddingValues(vertical = 2.dp),
    ) {
      itemsIndexed(items, key = { _, item -> item.id }) { idx, item ->
        val isActive = idx == activeIndex
        Box(
          modifier = Modifier
            .size(68.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.Black)
            .border(
              width = if (isActive) 2.5.dp else 1.dp,
              color = when {
                isActive -> MaterialTheme.colorScheme.primary
                item.selected -> MaterialTheme.colorScheme.outline
                else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
              },
              shape = RoundedCornerShape(8.dp),
            )
            .clickable { onSelectActive(idx) },
        ) {
          when (val media = item.media) {
            is StagedMediaState.Ready -> {
              LocalFileImage(
                file = media.localFile,
                maxDimensionPx = 256,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
              )
              if (!item.selected) {
                Box(
                  modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f)),
                )
              }
            }

            is StagedMediaState.Downloading -> {
              CircularProgressIndicator(
                modifier = Modifier
                  .size(20.dp)
                  .align(Alignment.Center),
                strokeWidth = 2.dp,
              )
            }

            is StagedMediaState.Failed -> {
              Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = "Failed",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier
                  .size(22.dp)
                  .align(Alignment.Center),
              )
            }
          }

          // Top-start check toggle pill
          if (item.media !is StagedMediaState.Failed) {
            Box(
              modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(
                  if (item.selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.55f),
                )
                .border(
                  width = 1.dp,
                  color = if (item.selected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.85f),
                  shape = CircleShape,
                )
                .clickable { onToggleSelected(item.id) },
              contentAlignment = Alignment.Center,
            ) {
              if (item.selected) {
                Icon(
                  imageVector = Icons.Default.Check,
                  contentDescription = "Included",
                  tint = MaterialTheme.colorScheme.onPrimary,
                  modifier = Modifier.size(13.dp),
                )
              }
            }
          }

          // Bottom-end DUP badge
          if (item.isExactDuplicate) {
            Surface(
              color = TagMetaColor.copy(alpha = 0.94f),
              shape = RoundedCornerShape(4.dp),
              modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(3.dp),
            ) {
              Text(
                text = "DUP",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Black,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
              )
            }
          }
        }
      }

      // Trailing "+ Add" tile
      item(key = "__add_more__") {
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.surfaceVariant,
          border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
          modifier = Modifier
            .size(68.dp)
            .clickable(onClick = onAddMore),
        ) {
          Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            Icon(
              imageVector = Icons.Default.Add,
              contentDescription = "Add more images",
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(22.dp),
            )
            Text(
              text = "Add",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
    }

    // Quick selection helpers for multi-image tweets / batches
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      val selectedCount = items.count { it.selected }
      val allSelected = selectedCount == items.count { it.media !is StagedMediaState.Failed }
      if (!allSelected) {
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = MaterialTheme.colorScheme.surfaceVariant,
          modifier = Modifier.clickable(onClick = onSelectAll),
        ) {
          Text(
            text = "Select all (${items.size})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          )
        }
      }
      val activeItem = items.getOrNull(activeIndex)
      if (activeItem != null && activeItem.media !is StagedMediaState.Failed && (selectedCount != 1 || !activeItem.selected)) {
        Surface(
          shape = RoundedCornerShape(999.dp),
          color = MaterialTheme.colorScheme.surfaceVariant,
          modifier = Modifier.clickable(onClick = onSelectOnlyActive),
        ) {
          Text(
            text = "Only #${activeIndex + 1}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicateResolutionCard(
  duplicate: DuplicateMatch,
  action: ImportDuplicateAction,
  repository: VaultRepository,
  onSelectAction: (ImportDuplicateAction) -> Unit,
  onOpenDiff: () -> Unit,
) {
  val existing = duplicate.existingDetail
  val existingFile = remember(existing.sha256, existing.extension) {
    repository.mediaFileFor(existing.sha256, existing.extension)
  }

  Surface(
    shape = RoundedCornerShape(10.dp),
    color = TagMetaColor.copy(alpha = 0.14f),
    border = BorderStroke(1.dp, TagMetaColor.copy(alpha = 0.55f)),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black),
        ) {
          LocalThumbnailImage(
            sha256 = existing.sha256,
            mediaFile = existingFile,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
              imageVector = Icons.Default.Warning,
              contentDescription = null,
              tint = TagMetaColor,
              modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
              text = "Exact duplicate in vault",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.SemiBold,
            )
          }
          Text(
            text = "${existing.tags.size} tags · ${existing.sources.size} sources · ${existing.width}×${existing.height}",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        TextButton(onClick = onOpenDiff) {
          Text("Compare", style = MaterialTheme.typography.labelMedium)
        }
      }

      SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        SegmentedButton(
          selected = action == ImportDuplicateAction.SKIP,
          onClick = { onSelectAction(ImportDuplicateAction.SKIP) },
          shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
        ) {
          Text("Skip", style = MaterialTheme.typography.labelMedium)
        }
        SegmentedButton(
          selected = action == ImportDuplicateAction.MERGE_METADATA,
          onClick = { onSelectAction(ImportDuplicateAction.MERGE_METADATA) },
          shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
        ) {
          Text("Merge metadata", style = MaterialTheme.typography.labelMedium)
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DuplicateDiffDialog(
  duplicate: DuplicateMatch,
  incomingTags: List<DraftTag>,
  incomingSources: List<String>,
  incomingNote: String,
  onDismiss: () -> Unit,
) {
  val existing = duplicate.existingDetail
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Existing Vault Post") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 360.dp)
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = "SHA-256: ${existing.sha256.take(16)}… · ${existing.width}×${existing.height}",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text("Currently in vault (${existing.tags.size} tags)", style = MaterialTheme.typography.labelMedium)
        if (existing.tags.isEmpty()) {
          Text("No tags yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            existing.tags.sorted().forEach { tag ->
              BooruTagChip(tag = tag)
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))

        Text("Incoming to merge (${incomingTags.size} tags)", style = MaterialTheme.typography.labelMedium)
        if (incomingTags.isEmpty()) {
          Text("No incoming tags", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            incomingTags.sorted().forEach { draft ->
              DraftTagChip(tag = draft, isInheritedShared = false, onRemove = null)
            }
          }
        }

        val newSources = incomingSources.filterNot { it in existing.sources }
        if (newSources.isNotEmpty()) {
          Text("New source URLs (+${newSources.size})", style = MaterialTheme.typography.labelMedium)
          newSources.forEach { url ->
            Text(
              text = url,
              style = MaterialTheme.typography.bodySmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.secondary,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }

        if (incomingNote.isNotBlank() && incomingNote.trim() != existing.note?.trim()) {
          Text("Incoming note (will replace existing note on merge)", style = MaterialTheme.typography.labelMedium)
          Text(
            text = incomingNote.trim(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text("Close")
      }
    },
  )
}

@Composable
fun AltTextBanner(
  altText: String,
  alreadyInNote: Boolean,
  onAddToNote: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(8.dp),
    color = MaterialTheme.colorScheme.surfaceVariant,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "Image alt text",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
        )
        Text(
          text = altText,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
        )
      }
      if (!alreadyInNote) {
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onAddToNote) {
          Text("Add to note", style = MaterialTheme.typography.labelSmall)
        }
      }
    }
  }
}

@Composable
fun AutoTagSetupBanner(
  onOpenSettings: () -> Unit,
  onDismiss: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.surfaceVariant,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    modifier = Modifier
      .fillMaxWidth()
      .clickable(onClick = onOpenSettings),
  ) {
    Row(
      modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Default.AutoAwesome,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(18.dp),
      )
      Spacer(Modifier.width(10.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "On-device auto-tagging",
          style = MaterialTheme.typography.labelMedium,
        )
        Text(
          text = "No classifier model installed · Tap to view setup",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(18.dp),
      )
      IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
        Icon(
          imageVector = Icons.Default.Close,
          contentDescription = "Dismiss",
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(15.dp),
        )
      }
    }
  }
}

@Composable
fun DraftTagChip(
  tag: DraftTag,
  isInheritedShared: Boolean,
  onRemove: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val accent = tagAccentColor(tag.namespace)
  val container = tagContainerColor(tag.namespace).let {
    if (isInheritedShared) it.copy(alpha = it.alpha * 0.55f) else it
  }

  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(999.dp),
    color = container,
    border = BorderStroke(
      width = if (isInheritedShared) 1.dp else 1.5.dp,
      color = accent.copy(alpha = if (isInheritedShared) 0.45f else 0.7f),
    ),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (isInheritedShared) {
        Text(
          text = "all",
          color = accent.copy(alpha = 0.78f),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
        )
        Spacer(Modifier.width(5.dp))
      } else if (tag.provenance is TagProvenance.AutoTagger) {
        Icon(
          imageVector = Icons.Default.AutoAwesome,
          contentDescription = "Auto-tagged",
          tint = accent.copy(alpha = 0.85f),
          modifier = Modifier.size(13.dp),
        )
        Spacer(Modifier.width(4.dp))
      }
      Text(
        text = tag.displayText,
        color = accent,
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (onRemove != null) {
        Spacer(Modifier.width(5.dp))
        Icon(
          imageVector = Icons.Default.Close,
          contentDescription = if (isInheritedShared) "Exclude ${tag.displayText} from this image" else "Remove ${tag.displayText}",
          tint = accent,
          modifier = Modifier
            .size(15.dp)
            .clickable(onClick = onRemove),
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DraftTagEditorSection(
  title: String,
  inheritedSharedTags: List<DraftTag>,
  localTags: List<DraftTag>,
  inputText: String,
  suggestions: List<TagWithCount>,
  onInputChange: (String) -> Unit,
  onCommitInput: () -> Unit,
  onSelectSuggestion: (TagEntity) -> Unit,
  onRemoveTagKey: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val imeBottomPx = WindowInsets.ime.getBottom(density)
  val statusBarTopPx = WindowInsets.statusBars.getTop(density)
  val gapPx = with(density) { 4.dp.roundToPx() }
  val focusRequester = remember { FocusRequester() }

  var fieldValue by remember {
    mutableStateOf(TextFieldValue(text = inputText, selection = TextRange(inputText.length)))
  }
  if (fieldValue.text != inputText) {
    fieldValue = TextFieldValue(text = inputText, selection = TextRange(inputText.length))
  }

  var fieldSize by remember { mutableStateOf(IntSize.Zero) }
  var fieldTopInWindow by remember { mutableStateOf(0) }
  var fieldBottomInWindow by remember { mutableStateOf(0) }
  var windowHeightPx by remember { mutableStateOf(0) }

  Column(modifier = modifier.fillMaxWidth()) {
    Text(
      text = title,
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(6.dp))

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      listOf(
        TagNamespace.ARTIST,
        TagNamespace.COPYRIGHT,
        TagNamespace.CHARACTER,
        TagNamespace.META,
      ).forEach { ns ->
        val accent = tagAccentColor(ns)
        Surface(
          shape = RoundedCornerShape(6.dp),
          color = tagContainerColor(ns),
          border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
          modifier = Modifier.clickable {
            val base = inputText.trimEnd()
            val prefix = "${ns.key}:"
            val updated = if (base.isEmpty()) prefix else "$base $prefix"
            fieldValue = TextFieldValue(text = updated, selection = TextRange(updated.length))
            onInputChange(updated)
            focusRequester.requestFocus()
          },
        ) {
          Text(
            text = "+${ns.key}:",
            color = accent,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          )
        }
      }
    }

    Spacer(Modifier.height(8.dp))

    Box(modifier = Modifier.fillMaxWidth()) {
      OutlinedTextField(
        value = fieldValue,
        onValueChange = { next ->
          fieldValue = next
          onInputChange(next.text)
        },
        modifier = Modifier
          .fillMaxWidth()
          .focusRequester(focusRequester)
          .onGloballyPositioned { coords ->
            fieldSize = coords.size
            val bounds = coords.boundsInWindow()
            fieldTopInWindow = bounds.top.toInt()
            fieldBottomInWindow = bounds.bottom.toInt()
            windowHeightPx = coords.parentLayoutCoordinates?.let {
              var root = it
              while (root.parentLayoutCoordinates != null) root = root.parentLayoutCoordinates!!
              root.size.height
            } ?: windowHeightPx
          },
        singleLine = true,
        placeholder = {
          Text(
            text = "Tag name, alias, or artist:new_name",
            style = MaterialTheme.typography.bodySmall,
          )
        },
        trailingIcon = {
          if (inputText.isNotBlank()) {
            IconButton(onClick = onCommitInput) {
              Icon(Icons.Default.Add, contentDescription = "Add tags")
            }
          }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onCommitInput() }),
      )

      if (suggestions.isNotEmpty() && inputText.isNotBlank() && fieldSize.width > 0) {
        val usableBottomPx = (windowHeightPx - imeBottomPx).coerceAtLeast(statusBarTopPx)
        val spaceBelowPx = (usableBottomPx - fieldBottomInWindow - gapPx).coerceAtLeast(0)
        val spaceAbovePx = (fieldTopInWindow - statusBarTopPx - gapPx).coerceAtLeast(0)
        val availablePx = maxOf(spaceBelowPx, spaceAbovePx)
        val maxDropdownHeight = with(density) { availablePx.toDp() }.coerceIn(96.dp, 210.dp)

        val positionProvider = remember(gapPx, statusBarTopPx, imeBottomPx) {
          AboveOrBelowFieldPositionProvider(
            gapPx = gapPx,
            statusBarTopPx = statusBarTopPx,
            imeBottomPx = imeBottomPx,
          )
        }

        Popup(
          popupPositionProvider = positionProvider,
          properties = PopupProperties(focusable = false, clippingEnabled = true),
        ) {
          TagSuggestionsDropdown(
            suggestions = suggestions.take(10),
            onSelect = onSelectSuggestion,
            maxHeight = maxDropdownHeight,
            modifier = Modifier.width(with(density) { fieldSize.width.toDp() }),
          )
        }
      }
    }

    if (inheritedSharedTags.isNotEmpty() || localTags.isNotEmpty()) {
      Spacer(Modifier.height(10.dp))
      val sharedKeys = inheritedSharedTags.mapTo(HashSet()) { it.stableKey }
      val combined = (inheritedSharedTags + localTags).distinctBy { it.stableKey }.sorted()
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        combined.forEach { tag ->
          DraftTagChip(
            tag = tag,
            isInheritedShared = tag.stableKey in sharedKeys,
            onRemove = { onRemoveTagKey(tag.stableKey) },
          )
        }
      }
    }
  }
}
