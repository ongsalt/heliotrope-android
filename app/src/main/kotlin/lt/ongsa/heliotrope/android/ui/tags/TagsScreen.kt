package lt.ongsa.heliotrope.android.ui.tags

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.repository.TagMutationResult
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagsScreen(
  repository: VaultRepository,
  onBack: () -> Unit,
  onSelectTag: (TagEntity) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val revision by repository.revision.collectAsState()
  var selectedNamespace by remember { mutableStateOf<TagNamespace?>(null) }
  var filterText by remember { mutableStateOf("") }
  var tags by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }

  // Dialog state: null = closed; editingExisting = null with showEditor = true -> Create New Tag
  var showEditor by remember { mutableStateOf(false) }
  var editingTag by remember { mutableStateOf<TagEntity?>(null) }

  LaunchedEffect(revision, selectedNamespace, filterText) {
    tags = repository.getAllTagsWithCounts(
      namespace = selectedNamespace,
      filterQuery = filterText.takeIf { it.isNotBlank() },
      includeUnused = true,
    )
  }

  if (showEditor) {
    TagEntityEditorDialog(
      existing = editingTag,
      repository = repository,
      onDismiss = {
        showEditor = false
        editingTag = null
      },
    )
  }

  Scaffold(
    topBar = {
      TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.background,
        ),
        navigationIcon = {
          IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        title = { Text("Tags (${tags.size})") },
        actions = {
          IconButton(
            onClick = {
              editingTag = null
              showEditor = true
            },
          ) {
            Icon(Icons.Default.Add, contentDescription = "Create tag")
          }
        },
      )
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
    ) {
      OutlinedTextField(
        value = filterText,
        onValueChange = { filterText = it },
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 4.dp),
        singleLine = true,
        placeholder = { Text("Filter tags or aliases...") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
          if (filterText.isNotEmpty()) {
            IconButton(onClick = { filterText = "" }) {
              Icon(Icons.Default.Close, contentDescription = "Clear")
            }
          }
        },
      )

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        FilterChip(
          selected = selectedNamespace == null,
          onClick = { selectedNamespace = null },
          label = { Text("All") },
        )
        TagNamespace.entries.forEach { ns ->
          FilterChip(
            selected = selectedNamespace == ns,
            onClick = { selectedNamespace = if (selectedNamespace == ns) null else ns },
            label = {
              Text(
                text = ns.label,
                color = if (selectedNamespace == ns) {
                  MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                  tagAccentColor(ns)
                },
              )
            },
          )
        }
      }

      if (tags.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          Text(
            text = "No tags found",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      } else {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
          items(tags, key = { it.tag.id }) { item ->
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .clickable { onSelectTag(item.tag) }
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Box(
                modifier = Modifier
                  .size(10.dp)
                  .clip(CircleShape)
                  .background(tagAccentColor(item.tag.namespace)),
              )
              Spacer(Modifier.width(12.dp))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = item.tag.displayText,
                  style = MaterialTheme.typography.bodyMedium,
                  fontFamily = FontFamily.Monospace,
                  color = tagAccentColor(item.tag.namespace),
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                if (item.tag.aliases.isNotEmpty()) {
                  Text(
                    text = "aliases: ${item.tag.aliases.joinToString(", ")}",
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
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              IconButton(
                onClick = {
                  editingTag = item.tag
                  showEditor = true
                },
              ) {
                Icon(
                  Icons.Default.Edit,
                  contentDescription = "Edit ${item.tag.displayText}",
                  modifier = Modifier.size(18.dp),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagEntityEditorDialog(
  existing: TagEntity?,
  repository: VaultRepository,
  onDismiss: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  var namespace by remember(existing?.id) { mutableStateOf(existing?.namespace ?: TagNamespace.GENERAL) }
  var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
  var aliases by remember(existing?.id) { mutableStateOf(existing?.aliases.orEmpty()) }
  var aliasInput by remember(existing?.id) { mutableStateOf("") }
  var errorMsg by remember(existing?.id) { mutableStateOf<String?>(null) }
  var conflictTarget by remember(existing?.id) { mutableStateOf<TagEntity?>(null) }
  var confirmDelete by remember(existing?.id) { mutableStateOf(false) }

  fun addAliasesFromInput(raw: String = aliasInput) {
    val tokens = raw.split(Regex("[\\s,]+"))
      .map(::normalizeTagName)
      .filter { it.isNotEmpty() }
    if (tokens.isNotEmpty()) {
      aliases = (aliases + tokens).distinct()
      aliasInput = ""
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (existing == null) "New Tag" else "Edit Tag") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Namespace selector
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text("Namespace", style = MaterialTheme.typography.labelMedium)
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            TagNamespace.entries.forEach { ns ->
              FilterChip(
                selected = namespace == ns,
                onClick = {
                  namespace = ns
                  conflictTarget = null
                  errorMsg = null
                },
                label = {
                  Text(
                    text = ns.label,
                    color = if (namespace == ns) MaterialTheme.colorScheme.onSecondaryContainer else tagAccentColor(ns),
                  )
                },
              )
            }
          }
        }

        // Canonical name
        OutlinedTextField(
          value = name,
          onValueChange = {
            name = it
            conflictTarget = null
            errorMsg = null
          },
          label = { Text("Name") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )

        // Aliases
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("Aliases (match in search & tagging)", style = MaterialTheme.typography.labelMedium)
          OutlinedTextField(
            value = aliasInput,
            onValueChange = { next ->
              if (next.endsWith(" ") || next.endsWith(",")) {
                addAliasesFromInput(next)
              } else {
                aliasInput = next
              }
            },
            placeholder = { Text("e.g. miku, mp (space or comma)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
              if (aliasInput.isNotBlank()) {
                IconButton(onClick = { addAliasesFromInput() }) {
                  Icon(Icons.Default.Add, contentDescription = "Add alias")
                }
              }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { addAliasesFromInput() }),
          )

          if (aliases.isNotEmpty()) {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              aliases.forEach { alias ->
                Surface(
                  shape = RoundedCornerShape(6.dp),
                  color = MaterialTheme.colorScheme.surfaceVariant,
                  border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = alias,
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                      Icons.Default.Close,
                      contentDescription = "Remove alias $alias",
                      modifier = Modifier
                        .size(14.dp)
                        .clickable { aliases = aliases - alias },
                    )
                  }
                }
              }
            }
          }
        }

        // Rename conflict -> offer lossless merge!
        conflictTarget?.let { target ->
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "'${target.displayText}' already exists.",
                style = MaterialTheme.typography.bodySmall,
              )
              if (existing != null) {
                Button(
                  onClick = {
                    scope.launch {
                      repository.mergeTag(sourceTagId = existing.id, targetTagId = target.id)
                      onDismiss()
                    }
                  },
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Icon(Icons.Default.Merge, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(Modifier.width(6.dp))
                  Text("Merge into ${target.displayText}")
                }
              }
            }
          }
        }

        errorMsg?.let { msg ->
          Text(
            text = msg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
          )
        }

        if (existing != null) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
          if (confirmDelete) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              OutlinedButton(
                onClick = { confirmDelete = false },
                modifier = Modifier.weight(1f),
              ) { Text("Keep") }
              Button(
                onClick = {
                  scope.launch {
                    repository.deleteTag(existing.id)
                    onDismiss()
                  }
                },
                modifier = Modifier.weight(1f),
              ) { Text("Confirm Delete") }
            }
          } else {
            TextButton(
              onClick = { confirmDelete = true },
            ) {
              Icon(
                Icons.Default.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
              )
              Spacer(Modifier.width(6.dp))
              Text("Delete Tag", color = MaterialTheme.colorScheme.error)
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          addAliasesFromInput()
          scope.launch {
            val res = if (existing == null) {
              repository.createTag(namespace, name, aliases)
            } else {
              repository.updateTag(existing.id, namespace, name, aliases)
            }
            when (res) {
              is TagMutationResult.Success -> onDismiss()
              is TagMutationResult.Conflict -> {
                conflictTarget = res.existingTag
                errorMsg = null
              }
              is TagMutationResult.Invalid -> {
                errorMsg = res.message
                conflictTarget = null
              }
            }
          }
        },
      ) {
        Text("Save")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel")
      }
    },
  )
}
