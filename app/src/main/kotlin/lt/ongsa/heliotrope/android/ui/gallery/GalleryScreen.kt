package lt.ongsa.heliotrope.android.ui.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LabelOff
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.NewLabel
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.milliseconds
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.ui.components.HeliotropeTopAppBar
import lt.ongsa.heliotrope.android.ui.theme.TactileButton
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.theme.TactileOutlinedButton
import lt.ongsa.heliotrope.android.ui.theme.TactileTextButton
import lt.ongsa.heliotrope.android.ui.theme.pressScaleFeedback
import lt.ongsa.heliotrope.android.ui.transition.perceptualSpring

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
  state: GalleryState,
  repository: VaultRepository,
  autoTagManager: AutoTagManager,
  allowSelectionBack: Boolean,
  allowEditorBack: Boolean,
  onOpenPost: (posts: List<PostSummary>, initialIndex: Int) -> Unit,
  onOpenImport: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenAutoTagSettings: () -> Unit = onOpenSettings,
  onOpenSearch: ((initialSelectedShas: Set<String>) -> Unit)? = null,
  externalSnackbar: Pair<Long, String>? = null,
  onConsumeExternalSnackbar: () -> Unit = {},
  onBack: (() -> Unit)? = null,
) {
  BackHandler(enabled = allowSelectionBack && state.isSelectionMode && !state.searchEditor.isOpen) {
    state.clearSelection()
  }

  LaunchedEffect(externalSnackbar?.first) {
    val msg = externalSnackbar?.second ?: return@LaunchedEffect
    onConsumeExternalSnackbar()
    state.showSnackbar(msg)
  }

  when (state.activeBatchDialog) {
    BatchDialogType.AddTags -> {
      BatchAddTagsDialog(
        selectedShas = state.selectedShas,
        repository = repository,
        autoTagManager = autoTagManager,
        onDismiss = state::dismissBatchDialog,
        onConfirm = state::applyBatchAddTags,
      )
    }

    BatchDialogType.AutoTag -> {
      BatchAutoTagDialog(
        selectedShas = state.selectedShas,
        repository = repository,
        autoTagManager = autoTagManager,
        onOpenAutoTagSettings = {
          state.clearSelection()
          onOpenAutoTagSettings()
        },
        onDismiss = state::dismissBatchDialog,
        onApplied = state::onBatchAutoTagApplied,
      )
    }

    BatchDialogType.RemoveTags -> {
      BatchRemoveTagsDialog(
        selectedShas = state.selectedShas,
        repository = repository,
        onDismiss = state::dismissBatchDialog,
        onConfirm = state::applyBatchRemoveTags,
      )
    }

    BatchDialogType.Delete -> {
      BatchDeleteConfirmDialog(
        selectedCount = state.selectedShas.size,
        onDismiss = state::dismissBatchDialog,
        onConfirm = state::confirmBatchDelete,
      )
    }

    null -> Unit
  }

  val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

  Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
      modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
      snackbarHost = {
        // Scaffold already offsets snackbarHost by systemBars bottom inset (+ 72.dp when FAB is
        // shown). When selection mode hides the FAB and shows the floating batch pill (14.dp + 56.dp),
        // keep the exact same 72.dp bottom clearance so the snackbar never overlaps or jumps.
        SnackbarHost(
          hostState = state.snackbarHostState,
          modifier = Modifier.padding(bottom = if (state.isSelectionMode) 72.dp else 0.dp),
        )
      },
      topBar = {
        if (state.isSelectionMode) {
          val palette = rememberSearchQueryPalette()
          TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
              containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
            navigationIcon = {
              TactileIconButton(onClick = state::clearSelection) {
                Icon(Icons.Default.Close, contentDescription = "Exit selection")
              }
            },
            title = {
              Column {
                Text(
                  text = "${state.selectedShas.size} selected",
                  style = MaterialTheme.typography.titleMedium,
                )
                if (state.isSearchPage && state.activeFilters.isNotEmpty()) {
                  val (firstLabel, firstNs) = searchFilterHiddenNamespaceLabel(state.activeFilters.first())
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                  ) {
                    Text(
                      text = firstLabel,
                      style = MaterialTheme.typography.labelSmall,
                      fontFamily = FontFamily.Monospace,
                      fontWeight = FontWeight.SemiBold,
                      color = palette.colorFor(firstNs),
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f, fill = false),
                    )
                    if (state.activeFilters.size > 1) {
                      Text(
                        text = "+${state.activeFilters.size - 1}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                      )
                    }
                  }
                }
              }
            },
            actions = {
              if (state.isSearchPage) {
                if (state.activeFilters.isNotEmpty()) {
                  TactileIconButton(onClick = state::clearFilters) {
                    Icon(
                      imageVector = Icons.Default.SearchOff,
                      contentDescription = "Clear search filter",
                      tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
                TactileIconButton(onClick = state::openSearchEditor) {
                  Icon(Icons.Default.Search, contentDescription = "Refine search")
                }
              } else if (onOpenSearch != null) {
                TactileIconButton(onClick = { onOpenSearch(state.handOffSelection()) }) {
                  Icon(Icons.Default.Search, contentDescription = "Search with selection")
                }
              }
              TactileIconButton(onClick = state::toggleSelectAllVisible) {
                Icon(
                  imageVector = if (state.allVisibleSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                  contentDescription = if (state.allVisibleSelected) "Deselect visible" else "Select all visible",
                )
              }
            },
          )
        } else if (state.isSearchPage) {
          SearchResultsTopBar(
            state = state,
            scrollBehavior = scrollBehavior,
            onBack = { onBack?.invoke() },
          )
        } else {
          HeliotropeTopAppBar(
            scrollBehavior = scrollBehavior,
            onBack = onBack,
            title = {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                  text = "Heliotrope",
                  style = MaterialTheme.typography.titleLarge,
                )
                if (state.isLoaded) {
                  Spacer(Modifier.width(8.dp))
                  Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                  ) {
                    Text(
                      text = state.posts.size.toString(),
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
              if (onOpenSearch != null) {
                TactileIconButton(onClick = { onOpenSearch(emptySet()) }) {
                  Icon(Icons.Default.Search, contentDescription = "Search")
                }
              }
              TactileIconButton(onClick = state::toggleSortOrder) {
                Icon(
                  imageVector = Icons.Default.SwapVert,
                  contentDescription = if (state.sortOrder == SortOrder.NEWEST) "Newest first" else "Oldest first",
                  tint = if (state.sortOrder == SortOrder.OLDEST) {
                    MaterialTheme.colorScheme.primary
                  } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                  },
                )
              }
              TactileIconButton(onClick = onOpenSettings) {
                Icon(Icons.Default.Settings, contentDescription = "Settings")
              }
            },
          )
        }
      },
      floatingActionButton = {
        if (!state.isSelectionMode && !state.isSearchPage) {
          val fabInteraction = remember { MutableInteractionSource() }
          FloatingActionButton(
            onClick = onOpenImport,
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
        if (state.isLoaded && state.posts.isEmpty()) {
          GalleryEmptyState(
            isSearchPage = state.isSearchPage,
            hasFilters = state.activeFilters.isNotEmpty(),
            onOpenImport = onOpenImport,
            onEditSearch = state::openSearchEditor,
            onClearFilters = state::clearFilters,
          )
        } else {
          GalleryGrid(
            posts = state.posts,
            repository = repository,
            gridState = state.gridState,
            selectionMode = state.isSelectionMode,
            selectedShas = state.selectedShas,
            onOpenPost = { index, _ -> onOpenPost(state.posts, index) },
            onLongPressPost = { post -> state.selectPost(post.sha256) },
            onToggleSelection = { post -> state.togglePostSelection(post.sha256) },
            bottomContentPadding = innerPadding.calculateBottomPadding() +
              if (state.isSearchPage && !state.isSelectionMode) 16.dp else 88.dp,
          )
        }

        // Pure slide without fadeIn/fadeOut: alpha < 1f wraps Surface(shadowElevation = 8.dp) in a
        // bounded HWUI offscreen saveLayer that clips its elevation shadow during the animation.
        // Placing padding inside AnimatedVisibility lets the full pill + shadow slide cleanly off
        // the bottom screen edge without clipping above the navigation bar.
        AnimatedVisibility(
          visible = state.isSelectionMode,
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
                TactileTextButton(onClick = { state.openBatchDialog(BatchDialogType.AddTags) }) {
                  Icon(Icons.Default.NewLabel, contentDescription = null, modifier = Modifier.size(17.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("Add", style = MaterialTheme.typography.labelMedium)
                }
                TactileTextButton(onClick = { state.openBatchDialog(BatchDialogType.RemoveTags) }) {
                  Icon(Icons.AutoMirrored.Filled.LabelOff, contentDescription = null, modifier = Modifier.size(17.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("Remove", style = MaterialTheme.typography.labelMedium)
                }
                TactileTextButton(onClick = { state.openBatchDialog(BatchDialogType.AutoTag) }) {
                  Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(17.dp))
                  Spacer(Modifier.width(4.dp))
                  Text("Auto-tag", style = MaterialTheme.typography.labelMedium)
                }
                TactileIconButton(onClick = { state.openBatchDialog(BatchDialogType.Delete) }) {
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

    if (state.isSearchPage) {
      SearchEditorOverlay(
        state = state.searchEditor,
        activeFilters = state.activeFilters,
        allowBack = allowEditorBack,
      )
    }
  }
}

@Composable
private fun GalleryEmptyState(
  isSearchPage: Boolean,
  hasFilters: Boolean,
  onOpenImport: () -> Unit,
  onEditSearch: () -> Unit,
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
          "Try editing or clearing the query to broaden your search."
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
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          if (isSearchPage) {
            TactileButton(onClick = onEditSearch) {
              Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("Edit Search")
            }
          }
          TactileOutlinedButton(onClick = onClearFilters) {
            Text("Clear Filter")
          }
        }
      }
    }
  }
}
