package lt.ongsa.heliotrope.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

@Composable
fun BooruTagChip(
  tag: TagEntity,
  modifier: Modifier = Modifier,
  count: Int? = null,
  matchedAlias: String? = null,
  onClick: (() -> Unit)? = null,
  onRemove: (() -> Unit)? = null,
) {
  val accent = tagAccentColor(tag.namespace)
  val container = tagContainerColor(tag.namespace)

  Surface(
    modifier = modifier.then(
      if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ),
    shape = RoundedCornerShape(6.dp),
    color = container,
    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = if (matchedAlias != null) "${tag.displayText} (≈$matchedAlias)" else tag.displayText,
        color = accent,
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (count != null) {
        Spacer(Modifier.width(5.dp))
        Text(
          text = count.toString(),
          color = accent.copy(alpha = 0.72f),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
        )
      }
      if (onRemove != null) {
        Spacer(Modifier.width(4.dp))
        Icon(
          imageVector = Icons.Default.Close,
          contentDescription = "Remove ${tag.displayText}",
          tint = accent,
          modifier = Modifier
            .size(14.dp)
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
        MaterialTheme.colorScheme.surfaceVariant
      }
      Surface(
        shape = RoundedCornerShape(6.dp),
        color = container,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = filter.displayText,
            color = accent,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Spacer(Modifier.width(4.dp))
          Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Remove ${filter.displayText}",
            tint = accent,
            modifier = Modifier
              .size(14.dp)
              .clickable(onClick = onRemove),
          )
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

    OutlinedTextField(
      value = inputText,
      onValueChange = onInputChange,
      modifier = Modifier.fillMaxWidth(),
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

    if (suggestions.isNotEmpty() && inputText.isNotBlank()) {
      Spacer(Modifier.height(6.dp))
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        suggestions.take(10).forEach { item ->
          BooruTagChip(
            tag = item.tag,
            count = item.postCount,
            matchedAlias = item.matchedAlias,
            onClick = { onSelectSuggestion(item.tag) },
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
