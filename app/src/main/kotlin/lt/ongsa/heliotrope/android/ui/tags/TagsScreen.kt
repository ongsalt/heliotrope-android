package lt.ongsa.heliotrope.android.ui.tags

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagsScreen(
  repository: VaultRepository,
  onBack: () -> Unit,
  onSelectTag: (TagEntity) -> Unit,
) {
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
        .padding(top = innerPadding.calculateTopPadding()),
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
        LazyColumn(
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(bottom = innerPadding.calculateBottomPadding() + 16.dp),
        ) {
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
