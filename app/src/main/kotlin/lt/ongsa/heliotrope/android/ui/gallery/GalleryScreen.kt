package lt.ongsa.heliotrope.android.ui.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LabelOff
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.NewLabel
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.ui.components.HeliotropeTopAppBar
import lt.ongsa.heliotrope.android.ui.components.SearchFilterChip
import lt.ongsa.heliotrope.android.ui.components.TagSuggestionsDropdown
import lt.ongsa.heliotrope.android.ui.theme.TactileButton
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.theme.TactileOutlinedButton
import lt.ongsa.heliotrope.android.ui.theme.TactileTextButton
import lt.ongsa.heliotrope.android.ui.theme.pressScaleFeedback
import lt.ongsa.heliotrope.android.ui.transition.perceptualSpring

private enum class BatchDialogType {
  AddTags,
  RemoveTags,
  AutoTag,
  Delete,
}

private class FocusFlag(var isFocused: Boolean = false)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GalleryScreen(
  repository: VaultRepository,
  autoTagManager: AutoTagManager,
  activeFilters: List<SearchFilter>,
  onActiveFiltersChange: (List<SearchFilter>) -> Unit,
  onOpenPost: (posts: List<PostSummary>, initialIndex: Int) -> Unit,
  onOpenImport: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenAutoTagSettings: () -> Unit = onOpenSettings,
  gridState: LazyGridState = rememberLazyGridState(),
  allowSelectionBack: Boolean = true,
  onSelectionModeChanged: (Boolean) -> Unit = {},
  externalSnackbar: Pair<Long, String>? = null,
  onConsumeExternalSnackbar: () -> Unit = {},
  onBack: (() -> Unit)? = null,
) {
  val scope = rememberCoroutineScope()
  val focusManager = LocalFocusManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val snackbarHostState = remember { SnackbarHostState() }
  val searchFocus = remember { FocusFlag() }
  val revision by repository.revision.collectAsState()

  fun dismissKeyboard() {
    if (!searchFocus.isFocused) return
    focusManager.clearFocus(force = true)
    keyboardController?.hide()
  }

  var sortOrder by remember { mutableStateOf(SortOrder.NEWEST) }
  var searchInput by remember { mutableStateOf("") }
  var posts by remember { mutableStateOf<List<PostSummary>>(emptyList()) }
  var suggestions by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var isLoaded by remember { mutableStateOf(false) }

  var selectedShas by remember { mutableStateOf<Set<String>>(emptySet()) }
  var activeBatchDialog by remember { mutableStateOf<BatchDialogType?>(null) }

  val isSelectionMode = selectedShas.isNotEmpty()

  fun updateSelection(next: Set<String>) {
    selectedShas = next
    onSelectionModeChanged(next.isNotEmpty())
  }

  fun clearSelection() {
    activeBatchDialog = null
    updateSelection(emptySet())
  }

  BackHandler(enabled = allowSelectionBack && isSelectionMode) {
    clearSelection()
  }

  LaunchedEffect(externalSnackbar?.first) {
    val msg = externalSnackbar?.second ?: return@LaunchedEffect
    onConsumeExternalSnackbar()
    snackbarHostState.showSnackbar(msg)
  }

  LaunchedEffect(revision, activeFilters, sortOrder) {
    posts = repository.searchPosts(SearchQuery(filters = activeFilters, sortOrder = sortOrder))
    isLoaded = true
  }

  LaunchedEffect(revision) {
    if (selectedShas.isNotEmpty()) {
      val stillActive = selectedShas.filterTo(LinkedHashSet()) { repository.hasActivePost(it) }
      if (stillActive.size != selectedShas.size) {
        updateSelection(stillActive)
      }
    }
  }

  LaunchedEffect(revision, searchInput, activeFilters) {
    val token = searchInput.substringAfterLast(' ').trim()
    val selectedIds = activeFilters.filterIsInstance<SearchFilter.ByTag>().map { it.tag.id }.toSet()
    suggestions = if (token.isNotEmpty()) {
      repository.suggestTags(token, limit = 15).filter { it.tag.id !in selectedIds }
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

  when (activeBatchDialog) {
    BatchDialogType.AddTags -> {
      val targetShas = selectedShas
      BatchAddTagsDialog(
        selectedShas = targetShas,
        repository = repository,
        autoTagManager = autoTagManager,
        onDismiss = { activeBatchDialog = null },
        onConfirm = { tagsToAdd ->
          activeBatchDialog = null
          scope.launch {
            val added = repository.batchAddTags(targetShas, tagsToAdd)
            val count = targetShas.size
            clearSelection()
            val msg = if (added > 0) {
              "Added ${tagsToAdd.size} ${if (tagsToAdd.size == 1) "tag" else "tags"} across $count ${if (count == 1) "post" else "posts"}"
            } else {
              "Selected posts already had those tags"
            }
            snackbarHostState.showSnackbar(msg)
          }
        },
      )
    }

    BatchDialogType.AutoTag -> {
      val targetShas = selectedShas
      BatchAutoTagDialog(
        selectedShas = targetShas,
        repository = repository,
        autoTagManager = autoTagManager,
        onOpenAutoTagSettings = {
          clearSelection()
          onOpenAutoTagSettings()
        },
        onDismiss = { activeBatchDialog = null },
        onApplied = { linksAdded, postsTouched ->
          activeBatchDialog = null
          clearSelection()
          scope.launch {
            val msg = if (linksAdded > 0) {
              "Applied $linksAdded auto-tag${if (linksAdded == 1) "" else "s"} across $postsTouched post${if (postsTouched == 1) "" else "s"}"
            } else {
              "Selected posts already had all predicted tags"
            }
            snackbarHostState.showSnackbar(msg)
          }
        },
      )
    }

    BatchDialogType.RemoveTags -> {
      val targetShas = selectedShas
      BatchRemoveTagsDialog(
        selectedShas = targetShas,
        repository = repository,
        onDismiss = { activeBatchDialog = null },
        onConfirm = { tagIdsToRemove ->
          activeBatchDialog = null
          scope.launch {
            val removed = repository.batchRemoveTags(targetShas, tagIdsToRemove)
            val count = targetShas.size
            clearSelection()
            val msg = if (removed > 0) {
              "Removed ${tagIdsToRemove.size} ${if (tagIdsToRemove.size == 1) "tag" else "tags"} across $count ${if (count == 1) "post" else "posts"}"
            } else {
              "No matching tags were removed"
            }
            snackbarHostState.showSnackbar(msg)
          }
        },
      )
    }

    BatchDialogType.Delete -> {
      val targetShas = selectedShas
      BatchDeleteConfirmDialog(
        selectedCount = targetShas.size,
        onDismiss = { activeBatchDialog = null },
        onConfirm = {
          activeBatchDialog = null
          scope.launch {
            val deleted = repository.batchDeletePosts(targetShas)
            clearSelection()
            if (deleted > 0) {
              snackbarHostState.showSnackbar("Deleted $deleted ${if (deleted == 1) "post" else "posts"}")
            }
          }
        },
      )
    }

    null -> Unit
  }

  val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    snackbarHost = {
      // Scaffold already offsets snackbarHost by systemBars bottom inset (+ 72.dp when FAB is
      // shown). When selection mode hides the FAB and shows the floating batch pill (14.dp + 56.dp),
      // keep the exact same 72.dp bottom clearance so the snackbar never overlaps or jumps.
      SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier.padding(bottom = if (isSelectionMode) 72.dp else 0.dp),
      )
    },
    topBar = {
      if (isSelectionMode) {
        val allVisibleSelected = posts.isNotEmpty() && posts.all { it.sha256 in selectedShas }
        TopAppBar(
          colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
          ),
          navigationIcon = {
            TactileIconButton(onClick = ::clearSelection) {
              Icon(Icons.Default.Close, contentDescription = "Exit selection")
            }
          },
          title = {
            Text(
              text = "${selectedShas.size} selected",
              style = MaterialTheme.typography.titleMedium,
            )
          },
          actions = {
            TactileIconButton(
              onClick = {
                val visibleShas = posts.mapTo(LinkedHashSet()) { it.sha256 }
                if (allVisibleSelected) {
                  updateSelection(selectedShas - visibleShas)
                } else {
                  updateSelection(selectedShas + visibleShas)
                }
              },
            ) {
              Icon(
                imageVector = if (allVisibleSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                contentDescription = if (allVisibleSelected) "Deselect visible" else "Select all visible",
              )
            }
          },
        )
      } else {
        HeliotropeTopAppBar(
          scrollBehavior = scrollBehavior,
          onBack = onBack,
          title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(
                text = if (onBack != null) "Search" else "Heliotrope",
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
            TactileIconButton(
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
            TactileIconButton(
              onClick = {
                dismissKeyboard()
                onOpenSettings()
              },
            ) {
              Icon(Icons.Default.Settings, contentDescription = "Settings")
            }
          },
        )
      }
    },
    floatingActionButton = {
      if (!isSelectionMode) {
        val fabInteraction = remember { MutableInteractionSource() }
        FloatingActionButton(
          onClick = {
            dismissKeyboard()
            onOpenImport()
          },
          modifier = Modifier.pressScaleFeedback(
            interactionSource = fabInteraction,
            pressedScale = 0.92f,
            pressedAlpha = 1f,
          ),
          interactionSource = fabInteraction,
          containerColor = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
        ) {
          Icon(Icons.Default.Add, contentDescription = "Import images")
        }
      }
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(top = innerPadding.calculateTopPadding()),
    ) {
      Column(modifier = Modifier.fillMaxSize()) {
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
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .onFocusChanged { searchFocus.isFocused = it.isFocused },
          singleLine = true,
          placeholder = {
            Text(
              text = "Search tags",
              style = MaterialTheme.typography.bodyMedium,
            )
          },
          leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
          trailingIcon = {
            if (searchInput.isNotEmpty() || activeFilters.isNotEmpty()) {
              TactileIconButton(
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

        Box(
          modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .imePadding(),
        ) {
          Column(modifier = Modifier.fillMaxSize()) {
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
              GalleryEmptyState(
                hasFilters = activeFilters.isNotEmpty(),
                onOpenImport = onOpenImport,
                onClearFilters = { onActiveFiltersChange(emptyList()) },
              )
            } else {
              GalleryGrid(
                posts = posts,
                repository = repository,
                gridState = gridState,
                selectionMode = isSelectionMode,
                selectedShas = selectedShas,
                onOpenPost = { index, _ ->
                  dismissKeyboard()
                  onOpenPost(posts, index)
                },
                onLongPressPost = { post ->
                  dismissKeyboard()
                  updateSelection(selectedShas + post.sha256)
                },
                onToggleSelection = { post ->
                  val next = if (post.sha256 in selectedShas) {
                    selectedShas - post.sha256
                  } else {
                    selectedShas + post.sha256
                  }
                  updateSelection(next)
                },
                bottomContentPadding = innerPadding.calculateBottomPadding() + 88.dp,
              )
            }
          }

          if (searchInput.isNotBlank() && suggestions.isNotEmpty()) {
            TagSuggestionsDropdown(
              suggestions = suggestions,
              onSelect = { chosen ->
                searchInput = ""
                suggestions = emptyList()
                onActiveFiltersChange((activeFilters + SearchFilter.ByTag(chosen)).distinct())
              },
              modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .zIndex(10f),
            )
          }
        }
      }

      // Pure slide without fadeIn/fadeOut: alpha < 1f wraps Surface(shadowElevation = 8.dp) in a
      // bounded HWUI offscreen saveLayer that clips its elevation shadow during the animation.
      // Placing padding inside AnimatedVisibility lets the full pill + shadow slide cleanly off
      // the bottom screen edge without clipping above the navigation bar.
      AnimatedVisibility(
        visible = isSelectionMode,
        enter = slideInVertically(
          animationSpec = perceptualSpring(duration = 280.milliseconds, bounce = 0.08f),
        ) { fullHeight -> fullHeight },
        exit = slideOutVertically(
          animationSpec = perceptualSpring(duration = 260.milliseconds, bounce = 0f),
        ) { fullHeight -> fullHeight },
        modifier = Modifier.align(Alignment.BottomCenter),
      ) {
        Box(
          modifier = Modifier
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
          Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(0.dp),
            ) {
              TactileTextButton(onClick = { activeBatchDialog = BatchDialogType.AddTags }) {
                Icon(Icons.Default.NewLabel, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add", style = MaterialTheme.typography.labelMedium)
              }
              TactileTextButton(onClick = { activeBatchDialog = BatchDialogType.RemoveTags }) {
                Icon(Icons.AutoMirrored.Filled.LabelOff, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Remove", style = MaterialTheme.typography.labelMedium)
              }
              TactileTextButton(onClick = { activeBatchDialog = BatchDialogType.AutoTag }) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Auto-tag", style = MaterialTheme.typography.labelMedium)
              }
              TactileIconButton(onClick = { activeBatchDialog = BatchDialogType.Delete }) {
                Icon(
                  Icons.Default.Delete,
                  contentDescription = "Delete selected",
                  tint = MaterialTheme.colorScheme.error,
                  modifier = Modifier.size(20.dp),
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun GalleryEmptyState(
  hasFilters: Boolean,
  onOpenImport: () -> Unit,
  onClearFilters: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        text = if (!hasFilters) "Your local vault is empty" else "No posts match all selected filters",
        style = MaterialTheme.typography.titleMedium,
      )
      Spacer(Modifier.height(8.dp))
      Text(
        text = if (!hasFilters) {
          "Tap + to import images manually or share a Twitter/X link directly into Heliotrope."
        } else {
          "Try removing a filter chip to broaden the search."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Spacer(Modifier.height(16.dp))
      if (!hasFilters) {
        TactileButton(onClick = onOpenImport) {
          Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(6.dp))
          Text("Import Images")
        }
      } else {
        TactileOutlinedButton(onClick = onClearFilters) {
          Text("Clear Filter")
        }
      }
    }
  }
}
