package lt.ongsa.heliotrope.android.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.ui.theme.TactileButton
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor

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
  TagInputEditorSection(
    title = "Tags",
    inputText = inputText,
    suggestions = suggestions,
    onInputChange = onInputChange,
    onCommitInput = onCommitInput,
    onSelectSuggestion = onSelectSuggestion,
    modifier = modifier,
    chips = if (tags.isNotEmpty()) {
      {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          tags.sorted().forEach { tag ->
            BooruTagChip(tag = tag, onRemove = { onRemoveTag(tag) })
          }
        }
      }
    } else {
      null
    },
  )
}

@Composable
fun TagInputEditorSection(
  title: String,
  inputText: String,
  suggestions: List<TagWithCount>,
  onInputChange: (String) -> Unit,
  onCommitInput: () -> Unit,
  onSelectSuggestion: (TagEntity) -> Unit,
  modifier: Modifier = Modifier,
  chips: (@Composable () -> Unit)? = null,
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
          modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable {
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
            TactileIconButton(onClick = onCommitInput) {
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

    if (chips != null) {
      Spacer(Modifier.height(10.dp))
      chips()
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
          TactileIconButton(onClick = onAddSource) {
            Icon(Icons.Default.Add, contentDescription = "Add source URL")
          }
        }
      },
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions(onDone = { onAddSource() }),
    )

    if (canFetchRemote && onFetchRemote != null) {
      Spacer(Modifier.height(6.dp))
      TactileButton(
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
              TactileIconButton(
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
