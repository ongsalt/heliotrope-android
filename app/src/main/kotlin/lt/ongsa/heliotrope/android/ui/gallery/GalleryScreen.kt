package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.parseTags
import lt.ongsa.heliotrope.android.ui.components.BooruTagChip

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GalleryScreen(
  repository: VaultRepository,
  selectedTags: List<Tag>,
  onSelectedTagsChange: (List<Tag>) -> Unit,
  onOpenPost: (String) -> Unit,
  onOpenImport: () -> Unit,
  onOpenTags: () -> Unit,
  onOpenVaultSettings: () -> Unit,
) {
  val revision by repository.revision.collectAsState()
  var sortOrder by remember { mutableStateOf(SortOrder.NEWEST) }
  var searchInput by remember { mutableStateOf("") }
  var posts by remember { mutableStateOf<List<PostSummary>>(emptyList()) }
  var suggestions by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var isLoaded by remember { mutableStateOf(false) }

  LaunchedEffect(revision, selectedTags, sortOrder) {
    posts = repository.searchPosts(SearchQuery(requiredTags = selectedTags, sortOrder = sortOrder))
    isLoaded = true
  }

  LaunchedEffect(revision, searchInput, selectedTags) {
    val token = searchInput.substringAfterLast(' ').trim()
    suggestions = if (token.isNotEmpty()) {
      repository.suggestTags(token, limit = 15)
        .filter { it.tag !in selectedTags }
    } else {
      emptyList()
    }
  }

  fun commitSearchInput() {
    val parsed = parseTags(searchInput)
    if (parsed.isNotEmpty()) {
      val merged = (selectedTags + parsed).distinct()
      onSelectedTagsChange(merged)
      searchInput = ""
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.background,
        ),
        title = {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
              text = "Heliotrope",
              style = MaterialTheme.typography.titleLarge,
            )
            if (isLoaded) {
              Spacer(Modifier.width(8.dp))
              Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
              ) {
                Text(
                  text = posts.size.toString(),
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = FontFamily.Monospace,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
              }
            }
          }
        },
        actions = {
          IconButton(
            onClick = {
              sortOrder = if (sortOrder == SortOrder.NEWEST) SortOrder.OLDEST else SortOrder.NEWEST
            },
          ) {
            Icon(
              imageVector = Icons.Default.SwapVert,
              contentDescription = if (sortOrder == SortOrder.NEWEST) "Newest first" else "Oldest first",
              tint = if (sortOrder == SortOrder.OLDEST) {
                MaterialTheme.colorScheme.primary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
            )
          }
          IconButton(onClick = onOpenTags) {
            Icon(Icons.AutoMirrored.Filled.Label, contentDescription = "Browse tags")
          }
          IconButton(onClick = onOpenVaultSettings) {
            Icon(Icons.Default.FolderZip, contentDescription = "Vault export and import")
          }
        },
      )
    },
    floatingActionButton = {
      FloatingActionButton(
        onClick = onOpenImport,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
      ) {
        Icon(Icons.Default.Add, contentDescription = "Import images")
      }
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
    ) {
      // Tag search bar
      OutlinedTextField(
        value = searchInput,
        onValueChange = { next ->
          if (next.endsWith(" ") && next.isNotBlank()) {
            val parsed = parseTags(next)
            if (parsed.isNotEmpty()) {
              onSelectedTagsChange((selectedTags + parsed).distinct())
              searchInput = ""
            } else {
              searchInput = next
            }
          } else {
            searchInput = next
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 4.dp),
        singleLine = true,
        placeholder = {
          Text(
            text = "Search tags (e.g. artist:foo blue_eyes)",
            style = MaterialTheme.typography.bodyMedium,
          )
        },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
          if (searchInput.isNotEmpty() || selectedTags.isNotEmpty()) {
            IconButton(
              onClick = {
                searchInput = ""
                onSelectedTagsChange(emptyList())
              },
            ) {
              Icon(Icons.Default.Close, contentDescription = "Clear search")
            }
          }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { commitSearchInput() }),
      )

      // Autocomplete strip
      if (suggestions.isNotEmpty()) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          suggestions.forEach { item ->
            BooruTagChip(
              tag = item.tag,
              count = item.postCount,
              onClick = {
                onSelectedTagsChange((selectedTags + item.tag).distinct())
                searchInput = ""
              },
            )
          }
        }
      }

      // Active search tag chips
      if (selectedTags.isNotEmpty()) {
        FlowRow(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          selectedTags.forEach { tag ->
            BooruTagChip(
              tag = tag,
              onRemove = { onSelectedTagsChange(selectedTags - tag) },
            )
          }
        }
      }

      Spacer(Modifier.height(4.dp))

      if (isLoaded && posts.isEmpty()) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
          contentAlignment = Alignment.Center,
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
              text = if (selectedTags.isEmpty()) {
                "Your local vault is empty"
              } else {
                "No posts match all selected tags"
              },
              style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(8.dp))
            Text(
              text = if (selectedTags.isEmpty()) {
                "Tap + to import images manually or share a Twitter/X link directly into Heliotrope."
              } else {
                "Try removing a tag chip to broaden the search."
              },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            if (selectedTags.isEmpty()) {
              Button(onClick = onOpenImport) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Import Images")
              }
            } else {
              OutlinedButton(onClick = { onSelectedTagsChange(emptyList()) }) {
                Text("Clear Filter")
              }
            }
          }
        }
      } else {
        LazyVerticalGrid(
          columns = GridCells.Fixed(3),
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(
            start = 2.dp,
            end = 2.dp,
            top = 2.dp,
            bottom = 88.dp,
          ),
          horizontalArrangement = Arrangement.spacedBy(2.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          items(posts, key = { it.sha256 }) { post ->
            val file = remember(post.sha256, post.extension) {
              repository.mediaFileFor(post.sha256, post.extension)
            }
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable { onOpenPost(post.sha256) },
            ) {
              AsyncImage(
                model = file,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
              )
              // Subtle format micro-badge in bottom-right
              Surface(
                color = Color.Black.copy(alpha = 0.55f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                  .align(Alignment.BottomEnd)
                  .padding(4.dp),
              ) {
                Text(
                  text = post.extension.uppercase(),
                  style = MaterialTheme.typography.labelSmall,
                  fontFamily = FontFamily.Monospace,
                  color = Color.White.copy(alpha = 0.85f),
                  modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                )
              }
            }
          }
        }
      }
    }
  }
}
