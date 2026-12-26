package lt.ongsa.heliotrope.android.ui.detail

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.ui.components.BooruTagChip
import lt.ongsa.heliotrope.android.ui.components.SourcesEditorSection
import lt.ongsa.heliotrope.android.ui.components.TagEditorSection
import lt.ongsa.heliotrope.android.ui.components.copyToClipboard
import lt.ongsa.heliotrope.android.ui.components.formatByteSize
import lt.ongsa.heliotrope.android.ui.components.formatImportMethod
import lt.ongsa.heliotrope.android.ui.components.formatTimestamp
import lt.ongsa.heliotrope.android.ui.components.openUrlInBrowser
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PostMetadataView(
  post: PostDetail,
  onTagClick: (TagEntity) -> Unit,
) {
  val context = LocalContext.current

  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text("Tags", style = MaterialTheme.typography.titleSmall)
    if (post.tags.isEmpty()) {
      Text(
        text = "No tags yet. Tap Edit to add tags.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else {
      val grouped = post.tags.groupBy { it.namespace }
      for (ns in TagNamespace.entries) {
        val nsTags = grouped[ns].orEmpty()
        if (nsTags.isEmpty()) continue
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = ns.label,
            style = MaterialTheme.typography.labelSmall,
            color = tagAccentColor(ns),
          )
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            nsTags.sorted().forEach { tag ->
              BooruTagChip(tag = tag, showNamespace = false, onClick = { onTagClick(tag) })
            }
          }
        }
      }
    }
  }

  HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text("Sources", style = MaterialTheme.typography.titleSmall)
    if (post.sources.isEmpty()) {
      Text(
        text = "No source URLs",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    } else {
      post.sources.forEach { url ->
        Surface(
          shape = RoundedCornerShape(8.dp),
          color = MaterialTheme.colorScheme.surfaceVariant,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable { openUrlInBrowser(context, url) }
              .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              Icons.Default.OpenInBrowser,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.secondary,
              modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
              text = url,
              style = MaterialTheme.typography.bodySmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.secondary,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
            IconButton(
              onClick = { copyToClipboard(context, "Source URL", url) },
              modifier = Modifier.size(28.dp),
            ) {
              Icon(
                Icons.Default.ContentCopy,
                contentDescription = "Copy URL",
                modifier = Modifier.size(16.dp),
              )
            }
          }
        }
      }
    }
  }

  if (!post.note.isNullOrBlank()) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text("Note", style = MaterialTheme.typography.titleSmall)
      Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = post.note,
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.padding(12.dp),
        )
      }
    }
  }
}

@Composable
fun PostMetadataEditForm(
  tags: List<TagEntity>,
  tagInput: String,
  tagSuggestions: List<TagWithCount>,
  sources: List<String>,
  sourceInput: String,
  note: String,
  onTagInputChange: (String) -> Unit,
  onCommitTags: () -> Unit,
  onSelectTagSuggestion: (TagEntity) -> Unit,
  onRemoveTag: (TagEntity) -> Unit,
  onSourceInputChange: (String) -> Unit,
  onAddSource: () -> Unit,
  onRemoveSource: (String) -> Unit,
  onNoteChange: (String) -> Unit,
  onCancel: () -> Unit,
  onSave: () -> Unit,
) {
  TagEditorSection(
    tags = tags,
    inputText = tagInput,
    suggestions = tagSuggestions,
    onInputChange = onTagInputChange,
    onCommitInput = onCommitTags,
    onSelectSuggestion = onSelectTagSuggestion,
    onRemoveTag = onRemoveTag,
  )

  SourcesEditorSection(
    sources = sources,
    inputText = sourceInput,
    onInputChange = onSourceInputChange,
    onAddSource = onAddSource,
    onRemoveSource = onRemoveSource,
  )

  Column {
    Text("Note", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(6.dp))
    OutlinedTextField(
      value = note,
      onValueChange = onNoteChange,
      modifier = Modifier.fillMaxWidth(),
      minLines = 2,
      maxLines = 6,
    )
  }

  Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    OutlinedButton(
      onClick = onCancel,
      modifier = Modifier.weight(1f),
    ) {
      Text("Cancel")
    }
    Button(
      onClick = onSave,
      modifier = Modifier.weight(1f),
    ) {
      Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
      Spacer(Modifier.width(6.dp))
      Text("Save")
    }
  }
}

@Composable
fun PostTechnicalMetadataCard(post: PostDetail) {
  val context = LocalContext.current
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text("Technical Metadata", style = MaterialTheme.typography.titleSmall)
    Surface(
      shape = RoundedCornerShape(8.dp),
      color = MaterialTheme.colorScheme.surfaceVariant,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth(),
        ) {
          MetaLine("SHA-256", post.sha256, modifier = Modifier.weight(1f))
          IconButton(
            onClick = { copyToClipboard(context, "SHA-256", post.sha256) },
            modifier = Modifier.size(28.dp),
          ) {
            Icon(
              Icons.Default.ContentCopy,
              contentDescription = "Copy SHA-256",
              modifier = Modifier.size(16.dp),
            )
          }
        }
        MetaLine("Dimensions", "${post.width} × ${post.height}")
        MetaLine("File Size", formatByteSize(post.fileSize))
        MetaLine("MIME / Ext", "${post.mimeType} (.${post.extension})")
        post.importMethod?.let { MetaLine("Import Method", formatImportMethod(it)) }
        post.originalFilename?.let { MetaLine("Original Name", it) }
        MetaLine("Added", formatTimestamp(post.createdAt))
        MetaLine("Updated", formatTimestamp(post.updatedAt))
      }
    }
  }
}

@Composable
private fun MetaLine(
  label: String,
  value: String,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall,
      fontFamily = FontFamily.Monospace,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}
