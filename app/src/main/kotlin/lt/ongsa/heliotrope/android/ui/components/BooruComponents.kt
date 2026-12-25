package lt.ongsa.heliotrope.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor

private val timestampFormatter: DateTimeFormatter =
  DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US).withZone(ZoneId.systemDefault())

fun formatByteSize(bytes: Long): String {
  if (bytes < 1024L) return "$bytes B"
  val kb = bytes / 1024.0
  if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
  val mb = kb / 1024.0
  if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
  return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatTimestamp(millis: Long): String =
  if (millis <= 0L) "-" else timestampFormatter.format(Instant.ofEpochMilli(millis))

/**
 * Committed / selected tag pill (applied filter or tag attached to a post).
 * Uses a solid tinted pill + crisp border so it stands apart clearly from autocomplete rows.
 */
@Composable
fun BooruTagChip(
  tag: TagEntity,
  modifier: Modifier = Modifier,
  count: Int? = null,
  onClick: (() -> Unit)? = null,
  onRemove: (() -> Unit)? = null,
) {
  val accent = tagAccentColor(tag.namespace)
  val container = tagContainerColor(tag.namespace)

  Surface(
    modifier = modifier.then(
      if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ),
    shape = RoundedCornerShape(999.dp),
    color = container,
    border = BorderStroke(1.5.dp, accent.copy(alpha = 0.7f)),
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
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (count != null) {
        Spacer(Modifier.width(5.dp))
        Text(
          text = count.toString(),
          color = accent.copy(alpha = 0.75f),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
        )
      }
      if (onRemove != null) {
        Spacer(Modifier.width(5.dp))
        Icon(
          imageVector = Icons.Default.Close,
          contentDescription = "Remove ${tag.displayText}",
          tint = accent,
          modifier = Modifier
            .size(15.dp)
            .clickable(onClick = onRemove),
        )
      }
    }
  }
}

@Composable
fun SearchFilterChip(
  filter: SearchFilter,
  onRemove: () -> Unit,
) {
  when (filter) {
    is SearchFilter.ByTag -> BooruTagChip(tag = filter.tag, onRemove = onRemove)
    is SearchFilter.ByTerm -> {
      val accent = if (filter.namespace != null) {
        tagAccentColor(filter.namespace)
      } else {
        MaterialTheme.colorScheme.secondary
      }
      val container = if (filter.namespace != null) {
        tagContainerColor(filter.namespace)
      } else {
        MaterialTheme.colorScheme.secondaryContainer
      }
      Surface(
        shape = RoundedCornerShape(999.dp),
        color = container,
        border = BorderStroke(1.5.dp, accent.copy(alpha = 0.7f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = filter.displayText,
            color = accent,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Spacer(Modifier.width(5.dp))
          Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Remove ${filter.displayText}",
            tint = accent,
            modifier = Modifier
              .size(15.dp)
              .clickable(onClick = onRemove),
          )
        }
      }
    }
  }
}

/**
 * Floating vertical autocomplete suggestion list. Visually distinct from committed tag pills
 * (elevated surface card + colored namespace dot + alias hint + post count + add icon) and
 * rendered as an overlay so selecting a suggestion never shifts the underlying layout.
 */
@Composable
fun TagSuggestionsDropdown(
  suggestions: List<TagWithCount>,
  onSelect: (TagEntity) -> Unit,
  modifier: Modifier = Modifier,
  maxHeight: Dp = 220.dp,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 6.dp,
    shadowElevation = 8.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = maxHeight)
        .verticalScroll(rememberScrollState()),
    ) {
      Text(
        text = "Suggested tags",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
      )
      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
      suggestions.forEachIndexed { idx, item ->
        val accent = tagAccentColor(item.tag.namespace)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect(item.tag) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier = Modifier
              .size(8.dp)
              .clip(CircleShape)
              .background(accent),
          )
          Spacer(Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = item.tag.displayText,
              style = MaterialTheme.typography.bodyMedium,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            if (item.matchedAlias != null) {
              Text(
                text = "alias: ${item.matchedAlias}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
          Spacer(Modifier.width(8.dp))
          Text(
            text = item.postCount.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(Modifier.width(8.dp))
          Icon(
            imageVector = Icons.Default.Add,
            contentDescription = "Add ${item.tag.displayText}",
            tint = accent,
            modifier = Modifier.size(16.dp),
          )
        }
        if (idx < suggestions.lastIndex) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagEditorSection(
  tags: List<TagEntity>,
  inputText: String,
  suggestions: List<TagWithCount>,
  onInputChange: (String) -> Unit,
  onCommitInput: () -> Unit,
  onSelectSuggestion: (TagEntity) -> Unit,
  onRemoveTag: (TagEntity) -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val imeBottomPx = WindowInsets.ime.getBottom(density)
  val statusBarTopPx = WindowInsets.statusBars.getTop(density)
  val gapPx = with(density) { 4.dp.roundToPx() }

  var fieldSize by remember { mutableStateOf(IntSize.Zero) }
  var fieldTopInWindow by remember { mutableStateOf(0) }
  var fieldBottomInWindow by remember { mutableStateOf(0) }
  var windowHeightPx by remember { mutableStateOf(0) }

  Column(modifier = modifier.fillMaxWidth()) {
    Text(
      text = "Tags",
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(6.dp))

    // Quick namespace prefix pills (for creating new namespaced tags)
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
            onInputChange(updated)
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
        value = inputText,
        onValueChange = onInputChange,
        modifier = Modifier
          .fillMaxWidth()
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

    if (tags.isNotEmpty()) {
      Spacer(Modifier.height(10.dp))
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        tags.sorted().forEach { tag ->
          BooruTagChip(tag = tag, onRemove = { onRemoveTag(tag) })
        }
      }
    }
  }
}

@Composable
fun SourcesEditorSection(
  sources: List<String>,
  inputText: String,
  onInputChange: (String) -> Unit,
  onAddSource: () -> Unit,
  onRemoveSource: (String) -> Unit,
  canFetchRemote: Boolean = false,
  fetchProviderLabel: String? = null,
  isFetchingRemote: Boolean = false,
  onFetchRemote: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier.fillMaxWidth()) {
    Text(
      text = "Source URLs",
      style = MaterialTheme.typography.titleSmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(6.dp))

    OutlinedTextField(
      value = inputText,
      onValueChange = onInputChange,
      modifier = Modifier.fillMaxWidth(),
      singleLine = true,
      placeholder = {
        Text(
          text = "https://x.com/... or Pixiv / Danbooru URL",
          style = MaterialTheme.typography.bodySmall,
        )
      },
      leadingIcon = { Icon(Icons.Default.Link, contentDescription = null) },
      trailingIcon = {
        if (inputText.isNotBlank()) {
          IconButton(onClick = onAddSource) {
            Icon(Icons.Default.Add, contentDescription = "Add source URL")
          }
        }
      },
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { onAddSource() }),
    )

    if (canFetchRemote && onFetchRemote != null) {
      Spacer(Modifier.height(6.dp))
      Button(
        onClick = onFetchRemote,
        enabled = !isFetchingRemote,
        modifier = Modifier.fillMaxWidth(),
      ) {
        if (isFetchingRemote) {
          CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onPrimary,
          )
          Spacer(Modifier.width(8.dp))
          Text("Fetching images...")
        } else {
          Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(8.dp))
          Text("Fetch images from ${fetchProviderLabel ?: "source"}")
        }
      }
    }

    if (sources.isNotEmpty()) {
      Spacer(Modifier.height(8.dp))
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        sources.forEach { url ->
          Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = url,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
              )
              IconButton(
                onClick = { onRemoveSource(url) },
                modifier = Modifier.size(28.dp),
              ) {
                Icon(
                  Icons.Default.Close,
                  contentDescription = "Remove source",
                  modifier = Modifier.size(16.dp),
                )
              }
            }
          }
        }
      }
    }
  }
}

private class AboveOrBelowFieldPositionProvider(
  private val gapPx: Int,
  private val statusBarTopPx: Int,
  private val imeBottomPx: Int,
) : PopupPositionProvider {
  override fun calculatePosition(
    anchorBounds: IntRect,
    windowSize: IntSize,
    layoutDirection: LayoutDirection,
    popupContentSize: IntSize,
  ): IntOffset {
    val usableBottom = (windowSize.height - imeBottomPx).coerceAtLeast(statusBarTopPx)
    val spaceBelow = (usableBottom - anchorBounds.bottom - gapPx).coerceAtLeast(0)
    val spaceAbove = (anchorBounds.top - statusBarTopPx - gapPx).coerceAtLeast(0)

    val y = when {
      spaceBelow >= popupContentSize.height -> anchorBounds.bottom + gapPx
      spaceAbove >= spaceBelow -> (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(statusBarTopPx)
      else -> (usableBottom - popupContentSize.height).coerceAtLeast(statusBarTopPx)
    }
    val x = anchorBounds.left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
    return IntOffset(x, y)
  }
}
