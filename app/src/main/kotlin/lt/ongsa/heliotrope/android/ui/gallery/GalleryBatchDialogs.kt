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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.ui.components.TagEditorSection
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor

@Composable
fun BatchAddTagsDialog(
  selectedCount: Int,
  repository: VaultRepository,
  onDismiss: () -> Unit,
  onConfirm: (List<TagEntity>) -> Unit,
) {
  val scope = rememberCoroutineScope()
  var tags by remember { mutableStateOf<List<TagEntity>>(emptyList()) }
  var inputText by remember { mutableStateOf("") }
  var suggestions by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var isSubmitting by remember { mutableStateOf(false) }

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

  val hasInput = tags.isNotEmpty() || parseTagInputs(inputText).isNotEmpty()
  val plural = if (selectedCount == 1) "post" else "posts"

  AlertDialog(
    onDismissRequest = { if (!isSubmitting) onDismiss() },
    title = { Text("Add tags to $selectedCount $plural") },
    text = {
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
    },
    confirmButton = {
      TextButton(
        enabled = hasInput && !isSubmitting,
        onClick = {
          isSubmitting = true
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
