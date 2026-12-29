package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.prefs.AppPreferences
import lt.ongsa.heliotrope.android.data.prefs.SearchEditorStyle
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs

enum class BatchDialogType {
  AddTags,
  RemoveTags,
  AutoTag,
  Delete,
}

sealed interface SearchSuggestionItem {
  data class NamespacePrefix(val namespace: TagNamespace) : SearchSuggestionItem
  data class Tag(val item: TagWithCount) : SearchSuggestionItem
}

/**
 * Self-contained state holder for the Search Editor overlay (both 2-Row Keyboard Strip and
 * M3 List layouts). Owns draft text, cursor-aware suggestions, visibility animation state, and
 * query submission without prop-drilling or `LaunchedEffect` sync chains.
 */
@Stable
class SearchEditorState(
  private val repository: VaultRepository,
  private val appPreferences: AppPreferences,
  private val scope: CoroutineScope,
  initialFilters: List<SearchFilter>,
  private val openInitially: Boolean,
  private val onApplyFilters: (List<SearchFilter>) -> Unit,
  private val onOpenChanged: (Boolean) -> Unit,
) {
  var isOpen by mutableStateOf(false)
    private set

  // Strictly hidden on frame 0 so navigating from Home always plays the enter animation.
  val visibleState: MutableTransitionState<Boolean> = MutableTransitionState(false)

  private var autoOpenPending by mutableStateOf(openInitially)

  val shouldAutoOpen: Boolean
    get() = autoOpenPending

  var queryValue by mutableStateOf(seedTextFieldValue(initialFilters))
    private set

  private var tagSuggestions by mutableStateOf<List<TagWithCount>>(emptyList())

  var hasQueriedSuggestions by mutableStateOf(false)
    private set

  val activeToken: ActiveSearchToken? by derivedStateOf {
    extractActiveTokenAtCursor(
      text = queryValue.text,
      cursor = queryValue.selection.start,
      selectionLength = queryValue.selection.length,
    )
  }

  val suggestions: List<SearchSuggestionItem> by derivedStateOf {
    val raw = activeToken?.raw ?: return@derivedStateOf emptyList()
    val prefixes = matchingNamespacePrefixes(raw)
    buildList(prefixes.size + tagSuggestions.size) {
      prefixes.forEach { add(SearchSuggestionItem.NamespacePrefix(it)) }
      tagSuggestions.forEach { add(SearchSuggestionItem.Tag(it)) }
    }
  }

  val editorStyle: StateFlow<SearchEditorStyle> get() = appPreferences.searchEditorStyle
  val recentQueries: StateFlow<List<String>> get() = appPreferences.recentSearchQueries

  private var suggestJob: Job? = null

  fun consumeAutoOpen(activeFilters: List<SearchFilter>) {
    if (!autoOpenPending) return
    autoOpenPending = false
    open(activeFilters)
  }

  fun open(activeFilters: List<SearchFilter>) {
    autoOpenPending = false
    suggestJob?.cancel()
    queryValue = seedTextFieldValue(activeFilters)
    tagSuggestions = emptyList()
    hasQueriedSuggestions = false
    isOpen = true
    visibleState.targetState = true
    onOpenChanged(true)
  }

  fun close() {
    autoOpenPending = false
    suggestJob?.cancel()
    isOpen = false
    visibleState.targetState = false
    onOpenChanged(false)
  }

  fun updateQuery(next: TextFieldValue) {
    queryValue = next
    scheduleSuggestQuery()
  }

  fun clearQuery() {
    updateQuery(TextFieldValue(""))
  }

  fun selectSuggestion(item: SearchSuggestionItem) {
    val next = when (item) {
      is SearchSuggestionItem.NamespacePrefix ->
        insertNamespacePrefix(queryValue, item.namespace)
      is SearchSuggestionItem.Tag ->
        replaceActiveToken(queryValue, item.item.tag.displayText, appendSpace = true)
    }
    updateQuery(next)
  }

  fun insertNamespace(namespace: TagNamespace) {
    updateQuery(insertNamespacePrefix(queryValue, namespace))
  }

  fun toggleEditorStyle() {
    val next = if (appPreferences.searchEditorStyle.value == SearchEditorStyle.KEYBOARD_STRIP) {
      SearchEditorStyle.M3_SEARCH_VIEW
    } else {
      SearchEditorStyle.KEYBOARD_STRIP
    }
    appPreferences.setSearchEditorStyle(next)
  }

  fun removeRecentQuery(query: String) {
    appPreferences.removeRecentSearchQuery(query)
  }

  fun clearRecentQueries() {
    appPreferences.clearRecentSearchQueries()
  }

  fun submit(raw: String = queryValue.text) {
    val parsedList = parseTagInputs(raw)
    if (parsedList.isEmpty()) {
      onApplyFilters(emptyList())
      close()
      return
    }
    appPreferences.recordRecentSearchQuery(raw)
    close()
    scope.launch {
      val resolved = parsedList.map { repository.resolveSearchFilter(it) }
      onApplyFilters(resolved.distinct())
    }
  }

  fun onVaultRevisionChanged() {
    if (isOpen && activeToken != null) {
      scheduleSuggestQuery()
    }
  }

  private fun scheduleSuggestQuery() {
    suggestJob?.cancel()
    val raw = activeToken?.raw
    if (!isOpen || raw.isNullOrBlank()) {
      tagSuggestions = emptyList()
      hasQueriedSuggestions = false
      return
    }
    suggestJob = scope.launch {
      val results = repository.suggestTags(raw, limit = 24)
      tagSuggestions = results
      hasQueriedSuggestions = true
    }
  }

  private fun seedTextFieldValue(filters: List<SearchFilter>): TextFieldValue {
    val formatted = formatFiltersToQuery(filters)
    val initialText = if (formatted.isNotEmpty()) "$formatted " else ""
    return TextFieldValue(
      text = initialText,
      selection = TextRange(initialText.length),
    )
  }
}

/**
 * Self-contained state holder for a Gallery or Search Results layer.
 * Owns posts, sort order, active search filters, multi-selection, batch mutations, snackbar,
 * and its nested [SearchEditorState].
 */
@Stable
class GalleryState(
  private val repository: VaultRepository,
  appPreferences: AppPreferences,
  private val scope: CoroutineScope,
  val isSearchPage: Boolean,
  initialFilters: List<SearchFilter>,
  initialSelectedShas: Set<String> = emptySet(),
  openEditorInitially: Boolean,
  val gridState: LazyGridState,
  private val onInteractiveChanged: (Boolean) -> Unit,
) {
  var activeFilters by mutableStateOf(initialFilters)
    private set

  var sortOrder by mutableStateOf(SortOrder.NEWEST)
    private set

  var posts by mutableStateOf<List<PostSummary>>(emptyList())
    private set

  var isLoaded by mutableStateOf(false)
    private set

  var selectedShas by mutableStateOf(initialSelectedShas)
    private set

  var activeBatchDialog by mutableStateOf<BatchDialogType?>(null)
    private set

  val snackbarHostState: SnackbarHostState = SnackbarHostState()

  val isSelectionMode: Boolean
    get() = selectedShas.isNotEmpty()

  val allVisibleSelected: Boolean
    get() = posts.isNotEmpty() && posts.all { it.sha256 in selectedShas }

  val searchEditor: SearchEditorState = SearchEditorState(
    repository = repository,
    appPreferences = appPreferences,
    scope = scope,
    initialFilters = initialFilters,
    openInitially = isSearchPage && openEditorInitially,
    onApplyFilters = ::applyFilters,
    onOpenChanged = { onInteractiveChanged(hasInteractiveChild) },
  )

  val hasInteractiveChild: Boolean
    get() = isSelectionMode || searchEditor.isOpen

  private var reloadJob: Job? = null

  /**
   * Keeps posts, tag filter chips, selection, and open search suggestions in sync with vault
   * mutations. Call once from a `LaunchedEffect(state)` at the layer host.
   */
  suspend fun observeVault() {
    repository.revision.collect {
      refreshAfterRevision()
    }
  }

  private suspend fun refreshAfterRevision() {
    if (activeFilters.any { it is SearchFilter.ByTag }) {
      activeFilters = activeFilters.mapNotNull { filter ->
        when (filter) {
          is SearchFilter.ByTag -> repository.getTagById(filter.tag.id)?.let(SearchFilter::ByTag)
          is SearchFilter.ByTerm -> filter
        }
      }
    }
    if (selectedShas.isNotEmpty()) {
      val stillActive = selectedShas.filterTo(LinkedHashSet()) { repository.hasActivePost(it) }
      if (stillActive.size != selectedShas.size) {
        updateSelection(stillActive)
      }
    }
    posts = repository.searchPosts(SearchQuery(filters = activeFilters, sortOrder = sortOrder))
    isLoaded = true
    searchEditor.onVaultRevisionChanged()
  }

  private fun reloadPosts() {
    reloadJob?.cancel()
    reloadJob = scope.launch {
      posts = repository.searchPosts(SearchQuery(filters = activeFilters, sortOrder = sortOrder))
      isLoaded = true
    }
  }

  fun applyFilters(next: List<SearchFilter>) {
    if (activeFilters == next) return
    activeFilters = next
    reloadPosts()
  }

  fun clearFilters() {
    applyFilters(emptyList())
  }

  fun toggleSortOrder() {
    sortOrder = if (sortOrder == SortOrder.NEWEST) SortOrder.OLDEST else SortOrder.NEWEST
    reloadPosts()
  }

  fun openSearchEditor() {
    if (!isSearchPage) return
    searchEditor.open(activeFilters)
  }

  fun selectPost(sha256: String) {
    updateSelection(selectedShas + sha256)
  }

  fun togglePostSelection(sha256: String) {
    val next = if (sha256 in selectedShas) selectedShas - sha256 else selectedShas + sha256
    updateSelection(next)
  }

  fun toggleSelectAllVisible() {
    val visibleShas = posts.mapTo(LinkedHashSet()) { it.sha256 }
    val next = if (allVisibleSelected) selectedShas - visibleShas else selectedShas + visibleShas
    updateSelection(next)
  }

  fun clearSelection() {
    activeBatchDialog = null
    updateSelection(emptySet())
  }

  /**
   * Transfers the current selection out to a pushed Search layer and clears selection on this layer.
   */
  fun handOffSelection(): Set<String> {
    val handedOff = selectedShas
    clearSelection()
    return handedOff
  }

  fun openBatchDialog(type: BatchDialogType) {
    activeBatchDialog = type
  }

  fun dismissBatchDialog() {
    activeBatchDialog = null
  }

  fun applyBatchAddTags(tagsToAdd: List<TagEntity>) {
    val targetShas = selectedShas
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
  }

  fun applyBatchRemoveTags(tagIdsToRemove: Set<String>) {
    val targetShas = selectedShas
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
  }

  fun onBatchAutoTagApplied(linksAdded: Int, postsTouched: Int) {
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
  }

  fun confirmBatchDelete() {
    val targetShas = selectedShas
    activeBatchDialog = null
    scope.launch {
      val deleted = repository.batchDeletePosts(targetShas)
      clearSelection()
      if (deleted > 0) {
        snackbarHostState.showSnackbar("Deleted $deleted ${if (deleted == 1) "post" else "posts"}")
      }
    }
  }

  fun showSnackbar(message: String) {
    scope.launch {
      snackbarHostState.showSnackbar(message)
    }
  }

  private fun updateSelection(next: Set<String>) {
    val wasSelecting = selectedShas.isNotEmpty()
    selectedShas = next
    if (wasSelecting != next.isNotEmpty()) {
      onInteractiveChanged(hasInteractiveChild)
    }
  }
}

@Composable
fun rememberGalleryState(
  repository: VaultRepository,
  appPreferences: AppPreferences,
  isSearchPage: Boolean,
  initialFilters: List<SearchFilter>,
  initialSelectedShas: Set<String> = emptySet(),
  openEditorInitially: Boolean,
  gridState: LazyGridState,
  onInteractiveChanged: (Boolean) -> Unit,
): GalleryState {
  val scope = rememberCoroutineScope()
  return remember(repository, appPreferences, isSearchPage, gridState) {
    GalleryState(
      repository = repository,
      appPreferences = appPreferences,
      scope = scope,
      isSearchPage = isSearchPage,
      initialFilters = initialFilters,
      initialSelectedShas = initialSelectedShas,
      openEditorInitially = openEditorInitially,
      gridState = gridState,
      onInteractiveChanged = onInteractiveChanged,
    )
  }
}
