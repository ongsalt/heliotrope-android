package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.ui.components.SearchFilterChip
import lt.ongsa.heliotrope.android.ui.components.TagSuggestionsDropdown
import lt.ongsa.heliotrope.android.ui.transition.LocalSharedTransitionScope
import lt.ongsa.heliotrope.android.ui.transition.PostZoomBoundsTransform
import lt.ongsa.heliotrope.android.ui.transition.postSharedBoundsKey
import lt.ongsa.heliotrope.android.ui.transition.thumbnailCacheKey

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalSharedTransitionApi::class)
@Composable
fun GalleryScreen(
  repository: VaultRepository,
  activeFilters: List<SearchFilter>,
  onActiveFiltersChange: (List<SearchFilter>) -> Unit,
  onOpenPost: (PostSummary) -> Unit,
  onOpenImport: () -> Unit,
  onOpenTags: () -> Unit,
  onOpenVaultSettings: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val sharedTransitionScope = LocalSharedTransitionScope.current
  val animatedVisibilityScope = LocalNavAnimatedContentScope.current
  val revision by repository.revision.collectAsState()
  var sortOrder by remember { mutableStateOf(SortOrder.NEWEST) }
  var searchInput by remember { mutableStateOf("") }
  var posts by remember { mutableStateOf<List<PostSummary>>(emptyList()) }
  var suggestions by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var isLoaded by remember { mutableStateOf(false) }

  LaunchedEffect(revision, activeFilters, sortOrder) {
    posts = repository.searchPosts(SearchQuery(filters = activeFilters, sortOrder = sortOrder))
    isLoaded = true
  }

  LaunchedEffect(revision, searchInput, activeFilters) {
    val token = searchInput.substringAfterLast(' ').trim()
    val selectedIds = activeFilters.filterIsInstance<SearchFilter.ByTag>().map { it.tag.id }.toSet()
    suggestions = if (token.isNotEmpty()) {
      repository.suggestTags(token, limit = 15)
        .filter { it.tag.id !in selectedIds }
    } else {
      emptyList()
    }
  }

  fun commitSearchInput(raw: String = searchInput) {
    val parsedList = parseTagInputs(raw)
    if (parsedList.isEmpty()) return
    searchInput = ""
    suggestions = emptyList()
    scope.launch {
      val resolved = parsedList.map { repository.resolveSearchFilter(it) }
      onActiveFiltersChange((activeFilters + resolved).distinct())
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
            Icon(Icons.AutoMirrored.Filled.Label, contentDescription = "Browse and manage tags")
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
      // Tag search bar (searches across all namespaces & aliases without requiring prefixes!)
      OutlinedTextField(
        value = searchInput,
        onValueChange = { next ->
          if (next.endsWith(" ") && next.isNotBlank() && !next.trimEnd().endsWith(":")) {
            commitSearchInput(next)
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
            text = "Search tags or aliases (no prefix needed)",
            style = MaterialTheme.typography.bodyMedium,
          )
        },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
          if (searchInput.isNotEmpty() || activeFilters.isNotEmpty()) {
            IconButton(
              onClick = {
                searchInput = ""
                suggestions = emptyList()
                onActiveFiltersChange(emptyList())
              },
            ) {
              Icon(Icons.Default.Close, contentDescription = "Clear search")
            }
          }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { commitSearchInput() }),
      )

      // Overlay Box: autocomplete floats over active chips & gallery grid with ZERO layout shift,
      // and imePadding ensures the dropdown stays strictly above the soft keyboard.
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .imePadding(),
      ) {
        Column(modifier = Modifier.fillMaxSize()) {
          // Active selected filter pills
          if (activeFilters.isNotEmpty()) {
            FlowRow(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              activeFilters.forEach { filter ->
                SearchFilterChip(
                  filter = filter,
                  onRemove = { onActiveFiltersChange(activeFilters - filter) },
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
                  text = if (activeFilters.isEmpty()) {
                    "Your local vault is empty"
                  } else {
                    "No posts match all selected filters"
                  },
                  style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                  text = if (activeFilters.isEmpty()) {
                    "Tap + to import images manually or share a Twitter/X link directly into Heliotrope."
                  } else {
                    "Try removing a filter chip to broaden the search."
                  },
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                if (activeFilters.isEmpty()) {
                  Button(onClick = onOpenImport) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import Images")
                  }
                } else {
                  OutlinedButton(onClick = { onActiveFiltersChange(emptyList()) }) {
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
                val request = remember(file, post.sha256) {
                  ImageRequest.Builder(context)
                    .data(file)
                    .memoryCacheKey(thumbnailCacheKey(post.sha256))
                    .build()
                }
                val sharedBoundsMod = if (sharedTransitionScope != null) {
                  with(sharedTransitionScope) {
                    Modifier.sharedBounds(
                      sharedContentState = rememberSharedContentState(key = postSharedBoundsKey(post.sha256)),
                      animatedVisibilityScope = animatedVisibilityScope,
                      enter = fadeIn(tween(180)),
                      exit = fadeOut(tween(140)),
                      boundsTransform = PostZoomBoundsTransform,
                      resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.Center,
                      ),
                    )
                  }
                } else {
                  Modifier
                }

                Box(
                  modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .then(sharedBoundsMod)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onOpenPost(post) },
                ) {
                  AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                  )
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

        if (searchInput.isNotBlank() && suggestions.isNotEmpty()) {
          TagSuggestionsDropdown(
            suggestions = suggestions,
            onSelect = { chosen ->
              // Synchronously clear input + suggestions so the dropdown vanishes in 1 frame with zero flicker.
              searchInput = ""
              suggestions = emptyList()
              val filter = SearchFilter.ByTag(chosen)
              onActiveFiltersChange((activeFilters + filter).distinct())
            },
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(horizontal = 12.dp, vertical = 4.dp)
              .zIndex(10f),
          )
        }
      }
    }
  }
}
