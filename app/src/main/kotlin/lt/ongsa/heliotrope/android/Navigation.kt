package lt.ongsa.heliotrope.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.prefs.SharePostSaveAction
import lt.ongsa.heliotrope.android.data.repository.BatchImportResult
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.ui.components.LocalVaultImageCache
import lt.ongsa.heliotrope.android.ui.detail.PostDetailPagerScreen
import lt.ongsa.heliotrope.android.ui.detail.PostDetailScreen
import lt.ongsa.heliotrope.android.ui.gallery.GalleryScreen
import lt.ongsa.heliotrope.android.ui.gallery.rememberGalleryState
import lt.ongsa.heliotrope.android.ui.importer.ImportScreen
import lt.ongsa.heliotrope.android.ui.importer.IncomingSharePayload
import lt.ongsa.heliotrope.android.ui.settings.AutoTagSettingsScreen
import lt.ongsa.heliotrope.android.ui.settings.SettingsScreen
import lt.ongsa.heliotrope.android.ui.tags.TagsScreen
import lt.ongsa.heliotrope.android.ui.theme.TactileTextButton
import lt.ongsa.heliotrope.android.ui.transition.DetailVisitController
import lt.ongsa.heliotrope.android.ui.transition.GalleryCellRegistry
import lt.ongsa.heliotrope.android.ui.transition.LocalDetailVisitController
import lt.ongsa.heliotrope.android.ui.transition.LocalGalleryCellRegistry
import lt.ongsa.heliotrope.android.ui.transition.PushLayerContainer
import lt.ongsa.heliotrope.android.ui.transition.ScreenCornerRadiiPx
import lt.ongsa.heliotrope.android.ui.transition.rememberScreenCornerRadiiPx
import lt.ongsa.heliotrope.android.ui.vault.VaultSettingsScreen

private val layerIdGenerator = AtomicLong(1L)
private fun nextLayerId(): Long = layerIdGenerator.getAndIncrement()

private data class DetailVisitEntry(
  val id: Long,
  val posts: List<PostSummary>,
  val initialIndex: Int,
  val controller: DetailVisitController,
)

private sealed interface NavLayer {
  val id: Long

  data class Gallery(
    override val id: Long = nextLayerId(),
    val initialFilters: List<SearchFilter> = emptyList(),
    val isSearchPage: Boolean = false,
    val openEditorInitially: Boolean = false,
    val initialSelectedShas: Set<String> = emptySet(),
  ) : NavLayer

  data class Import(
    override val id: Long = nextLayerId(),
    val sessionId: Long,
  ) : NavLayer

  data class Settings(
    override val id: Long = nextLayerId(),
  ) : NavLayer

  data class AutoTagSettings(
    override val id: Long = nextLayerId(),
  ) : NavLayer

  data class Tags(
    override val id: Long = nextLayerId(),
  ) : NavLayer

  data class VaultPortability(
    override val id: Long = nextLayerId(),
  ) : NavLayer

  data class StandalonePost(
    override val id: Long = nextLayerId(),
    val sha256: String,
  ) : NavLayer
}

/**
 * Synchronous lifecycle wrapper for a [NavLayer] in [MainNavigation.stack].
 * Separating [isClosing] from visual removal ensures rapid Back gestures immediately hand off
 * Back & gesture ownership to the next non-closing layer on Frame 0 (exact 1:1 Back count; see
 * `docs/navigation-state-machine.md`).
 */
@Stable
private class NavLayerEntry(val layer: NavLayer) {
  val id: Long get() = layer.id
  var isClosing by mutableStateOf(false)
  var hasInteractiveChild by mutableStateOf(
    (layer as? NavLayer.Gallery)?.initialSelectedShas?.isNotEmpty() == true,
  )
  var hasUnsavedImportWork by mutableStateOf(false)
  var onInterceptGesturePop: (() -> Boolean)? = null
}

@Composable
fun MainNavigation(
  app: HeliotropeApp,
  incomingShare: IncomingSharePayload?,
  onConsumeIncomingShare: () -> Unit,
  onReturnToShareCaller: () -> Unit = {},
) {
  val stack = remember { mutableStateListOf(NavLayerEntry(NavLayer.Gallery())) }
  var activeShareForImport by remember { mutableStateOf<IncomingSharePayload?>(null) }
  var appendedShareForImport by remember { mutableStateOf<IncomingSharePayload?>(null) }
  var shareConflictPayload by remember { mutableStateOf<IncomingSharePayload?>(null) }
  var rootSnackbar by remember { mutableStateOf<Pair<Long, String>?>(null) }

  val sharePostSaveAction by app.appPreferences.sharePostSaveAction.collectAsState()
  val focusManager = LocalFocusManager.current
  val keyboardController = LocalSoftwareKeyboardController.current

  fun hideKeyboard() {
    focusManager.clearFocus(force = true)
    keyboardController?.hide()
  }

  fun pushLayer(layer: NavLayer) {
    hideKeyboard()
    stack.add(NavLayerEntry(layer))
  }

  fun removeLayer(layerId: Long) {
    if (stack.size <= 1) return
    val idx = stack.indexOfLast { it.id == layerId }
    if (idx > 0) stack.removeAt(idx)
  }

  fun pushSearchFromHome(initialSelectedShas: Set<String> = emptySet()) {
    val topActive = stack.lastOrNull { !it.isClosing }
    if (topActive != null && topActive.id != stack.first().id) return
    pushLayer(
      NavLayer.Gallery(
        isSearchPage = true,
        openEditorInitially = true,
        initialSelectedShas = initialSelectedShas,
      ),
    )
  }

  fun pushTagSearch(tag: TagEntity) {
    pushLayer(
      NavLayer.Gallery(
        initialFilters = listOf(SearchFilter.ByTag(tag)),
        isSearchPage = true,
        openEditorInitially = false,
      ),
    )
  }

  fun startFreshImport(payload: IncomingSharePayload?) {
    val existingImport = stack.lastOrNull { !it.isClosing && it.layer is NavLayer.Import }
    if (existingImport != null) {
      stack.remove(existingImport)
    }
    activeShareForImport = payload
    appendedShareForImport = null
    pushLayer(NavLayer.Import(sessionId = payload?.id ?: System.nanoTime()))
  }

  LaunchedEffect(incomingShare?.id) {
    val payload = incomingShare ?: return@LaunchedEffect
    onConsumeIncomingShare()
    val existingImport = stack.lastOrNull { !it.isClosing && it.layer is NavLayer.Import }
    if (existingImport != null && existingImport.hasUnsavedImportWork) {
      shareConflictPayload = payload
    } else {
      startFreshImport(payload)
    }
  }

  // Synchronous Back & gesture owner: highest non-closing layer in stack (zero LaunchedEffect lag).
  val topActiveLayerId = stack.lastOrNull { !it.isClosing }?.id

  CompositionLocalProvider(LocalVaultImageCache provides app.imageCache) {
    Box(modifier = Modifier.fillMaxSize()) {
      stack.forEachIndexed { index, entry ->
        val isTopActiveLayer = entry.id == topActiveLayerId
        key(entry.id) {
          when (val layer = entry.layer) {
            is NavLayer.Gallery -> {
              if (index == 0) {
                GalleryLayerHost(
                  app = app,
                  initialFilters = layer.initialFilters,
                  isSearchPage = false,
                  openEditorInitially = false,
                  isTopLayer = isTopActiveLayer,
                  onBackLayer = null,
                  onSyncInteractiveDetail = { entry.hasInteractiveChild = it },
                  onOpenSearchFromHome = ::pushSearchFromHome,
                  onPushTagSearch = ::pushTagSearch,
                  onOpenImport = { startFreshImport(null) },
                  onOpenSettings = { pushLayer(NavLayer.Settings()) },
                  onOpenAutoTagSettings = { pushLayer(NavLayer.AutoTagSettings()) },
                  externalSnackbar = rootSnackbar,
                  onConsumeExternalSnackbar = { rootSnackbar = null },
                )
              } else {
                PushLayerContainer(
                  isTopLayer = isTopActiveLayer,
                  childHandlesBack = entry.hasInteractiveChild,
                  onStartClosing = { entry.isClosing = true },
                  onPopped = { removeLayer(entry.id) },
                ) { requestPop ->
                  GalleryLayerHost(
                    app = app,
                    initialFilters = layer.initialFilters,
                    initialSelectedShas = layer.initialSelectedShas,
                    isSearchPage = layer.isSearchPage,
                    openEditorInitially = layer.openEditorInitially,
                    isTopLayer = isTopActiveLayer,
                    onBackLayer = requestPop,
                    onSyncInteractiveDetail = { entry.hasInteractiveChild = it },
                    onOpenSearchFromHome = null,
                    onPushTagSearch = ::pushTagSearch,
                    onOpenImport = { startFreshImport(null) },
                    onOpenSettings = { pushLayer(NavLayer.Settings()) },
                    onOpenAutoTagSettings = { pushLayer(NavLayer.AutoTagSettings()) },
                  )
                }
              }
            }

            is NavLayer.Import -> {
              PushLayerContainer(
                isTopLayer = isTopActiveLayer,
                childHandlesBack = entry.hasInteractiveChild,
                onStartClosing = { entry.isClosing = true },
                onPopped = {
                  activeShareForImport = null
                  appendedShareForImport = null
                  removeLayer(entry.id)
                },
                hasPopGuard = entry.hasUnsavedImportWork,
                onBeforeGesturePop = { entry.onInterceptGesturePop?.invoke() ?: true },
              ) { requestPop ->
                ImportScreen(
                  sessionId = layer.sessionId,
                  repository = app.vaultRepository,
                  sourceExtractors = app.sourceExtractors,
                  autoTagManager = app.autoTagManager,
                  initialShare = activeShareForImport?.takeIf { it.id == layer.sessionId },
                  appendedShare = appendedShareForImport,
                  onConsumeAppendedShare = { appendedShareForImport = null },
                  isTopLayer = isTopActiveLayer,
                  onOpenAutoTagSettings = { pushLayer(NavLayer.AutoTagSettings()) },
                  onBackOwnershipChanged = { entry.hasInteractiveChild = it },
                  onHasUnsavedWorkChanged = { entry.hasUnsavedImportWork = it },
                  onRegisterGesturePopGuard = { guard -> entry.onInterceptGesturePop = guard },
                  onBack = requestPop,
                  onSaved = { result, launchedFromShare ->
                    activeShareForImport = null
                    appendedShareForImport = null
                    removeLayer(entry.id)
                    if (launchedFromShare && sharePostSaveAction == SharePostSaveAction.RETURN_TO_CALLER) {
                      onReturnToShareCaller()
                    } else if (result.savedShas.size == 1) {
                      pushLayer(NavLayer.StandalonePost(sha256 = result.savedShas.first()))
                    } else if (result.savedShas.isNotEmpty()) {
                      rootSnackbar = System.nanoTime() to formatBatchSaveSummary(result)
                    }
                  },
                )
              }
            }

            is NavLayer.Settings -> {
              PushLayerContainer(
                isTopLayer = isTopActiveLayer,
                childHandlesBack = false,
                onStartClosing = { entry.isClosing = true },
                onPopped = { removeLayer(entry.id) },
              ) { requestPop ->
                SettingsScreen(
                  repository = app.vaultRepository,
                  sourceExtractors = app.sourceExtractors,
                  appPreferences = app.appPreferences,
                  autoTagManager = app.autoTagManager,
                  onBack = requestPop,
                  onOpenTags = { pushLayer(NavLayer.Tags()) },
                  onOpenVaultPortability = { pushLayer(NavLayer.VaultPortability()) },
                  onOpenAutoTagSettings = { pushLayer(NavLayer.AutoTagSettings()) },
                )
              }
            }

            is NavLayer.AutoTagSettings -> {
              PushLayerContainer(
                isTopLayer = isTopActiveLayer,
                childHandlesBack = false,
                onStartClosing = { entry.isClosing = true },
                onPopped = { removeLayer(entry.id) },
              ) { requestPop ->
                AutoTagSettingsScreen(
                  autoTagManager = app.autoTagManager,
                  onBack = requestPop,
                )
              }
            }

            is NavLayer.Tags -> {
              PushLayerContainer(
                isTopLayer = isTopActiveLayer,
                childHandlesBack = false,
                onStartClosing = { entry.isClosing = true },
                onPopped = { removeLayer(entry.id) },
              ) { requestPop ->
                TagsScreen(
                  repository = app.vaultRepository,
                  onBack = requestPop,
                  onSelectTag = ::pushTagSearch,
                )
              }
            }

            is NavLayer.VaultPortability -> {
              PushLayerContainer(
                isTopLayer = isTopActiveLayer,
                childHandlesBack = false,
                onStartClosing = { entry.isClosing = true },
                onPopped = { removeLayer(entry.id) },
              ) { requestPop ->
                VaultSettingsScreen(
                  repository = app.vaultRepository,
                  safPortability = app.safPortability,
                  sourceExtractors = app.sourceExtractors,
                  thumbnailStore = app.thumbnailStore,
                  onBack = requestPop,
                )
              }
            }

            is NavLayer.StandalonePost -> {
              PushLayerContainer(
                isTopLayer = isTopActiveLayer,
                childHandlesBack = entry.hasInteractiveChild,
                onStartClosing = { entry.isClosing = true },
                onPopped = { removeLayer(entry.id) },
              ) { requestPop ->
                PostDetailScreen(
                  sha256 = layer.sha256,
                  isTopLayer = isTopActiveLayer,
                  repository = app.vaultRepository,
                  autoTagManager = app.autoTagManager,
                  onBack = requestPop,
                  onTagClick = ::pushTagSearch,
                  onOpenAutoTagSettings = { pushLayer(NavLayer.AutoTagSettings()) },
                  onSubModeChanged = { entry.hasInteractiveChild = it },
                )
              }
            }
          }
        }
      }

      shareConflictPayload?.let { incoming ->
        AlertDialog(
          onDismissRequest = { shareConflictPayload = null },
          title = { Text("Import already in progress") },
          text = {
            Text(
              "You already have staged items in your current import session. Add the new share to it, or discard the current session and start fresh?",
            )
          },
          confirmButton = {
            TactileTextButton(
              onClick = {
                appendedShareForImport = incoming
                shareConflictPayload = null
              },
            ) {
              Text("Add to current")
            }
          },
          dismissButton = {
            TactileTextButton(
              onClick = {
                shareConflictPayload = null
                startFreshImport(incoming)
              },
            ) {
              Text("Start new")
            }
          },
        )
      }
    }
  }
}

private fun formatBatchSaveSummary(result: BatchImportResult): String {
  val parts = ArrayList<String>(2)
  if (result.newCount > 0) {
    val noun = if (result.newCount == 1) "image" else "images"
    parts.add("Saved ${result.newCount} $noun")
  }
  if (result.mergedCount > 0) {
    val noun = if (result.mergedCount == 1) "duplicate" else "duplicates"
    parts.add("merged ${result.mergedCount} $noun")
  }
  return parts.joinToString(", ").ifEmpty { "Nothing saved" }
}

/**
 * Self-contained Gallery + multi-inflight `PostDetail` zoom host.
 * Each opened post becomes its own [DetailVisitEntry] in [detailVisits] ordered oldest -> newest,
 * so closing visits continue shrinking smoothly underneath while newly opened visits (both their
 * opaque detail page AND hero image) render cleanly above them with strictly higher z-index.
 */
@Composable
private fun GalleryLayerHost(
  app: HeliotropeApp,
  initialFilters: List<SearchFilter>,
  initialSelectedShas: Set<String> = emptySet(),
  isSearchPage: Boolean,
  openEditorInitially: Boolean,
  isTopLayer: Boolean,
  onBackLayer: (() -> Unit)?,
  onSyncInteractiveDetail: (Boolean) -> Unit = {},
  onOpenSearchFromHome: ((Set<String>) -> Unit)? = null,
  onPushTagSearch: (TagEntity) -> Unit,
  onOpenImport: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenAutoTagSettings: () -> Unit,
  externalSnackbar: Pair<Long, String>? = null,
  onConsumeExternalSnackbar: () -> Unit = {},
) {
  val cellRegistry = remember { GalleryCellRegistry() }
  val screenCorners = rememberScreenCornerRadiiPx()
  cellRegistry.screenCorners = screenCorners

  val detailVisits = remember { mutableStateListOf<DetailVisitEntry>() }
  val gridState = rememberLazyGridState()
  val scope = rememberCoroutineScope()
  val focusManager = LocalFocusManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val density = LocalDensity.current
  val dismissThresholdPx = with(density) { 220.dp.toPx() }
  val edgeGuardPx = with(density) { 28.dp.toPx() }
  val minDragCornerPx = with(density) { 28.dp.toPx() }
  val maxVelocityPxPerSec = with(density) { 4000.dp.toPx() }

  val topInteractiveVisitId = detailVisits.lastOrNull { it.controller.isInteractive }?.id

  val galleryState = rememberGalleryState(
    repository = app.vaultRepository,
    appPreferences = app.appPreferences,
    isSearchPage = isSearchPage,
    initialFilters = initialFilters,
    initialSelectedShas = initialSelectedShas,
    openEditorInitially = openEditorInitially,
    gridState = gridState,
    onInteractiveChanged = { galleryInteractive ->
      onSyncInteractiveDetail(
        galleryInteractive || detailVisits.any { it.controller.isInteractive },
      )
    },
  )

  fun syncHasInteractiveChild() {
    onSyncInteractiveDetail(
      galleryState.hasInteractiveChild || detailVisits.any { it.controller.isInteractive },
    )
  }

  LaunchedEffect(galleryState) {
    galleryState.observeVault()
  }

  fun removeVisit(visit: DetailVisitEntry) {
    visit.controller.cancelAll()
    detailVisits.removeAll { it.id == visit.id }
    cellRegistry.activeVisits.remove(visit.controller)
    syncHasInteractiveChild()
  }

  CompositionLocalProvider(LocalGalleryCellRegistry provides cellRegistry) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .onGloballyPositioned { coords ->
          cellRegistry.rootCoords = coords
        },
    ) {
      GalleryScreen(
        state = galleryState,
        repository = app.vaultRepository,
        autoTagManager = app.autoTagManager,
        allowSelectionBack = isTopLayer && galleryState.isSelectionMode && !galleryState.searchEditor.isOpen && topInteractiveVisitId == null,
        allowEditorBack = isTopLayer && galleryState.searchEditor.isOpen && topInteractiveVisitId == null,
        onOpenSearch = onOpenSearchFromHome,
        externalSnackbar = externalSnackbar,
        onConsumeExternalSnackbar = onConsumeExternalSnackbar,
        onOpenPost = { queryPosts, initialIndex ->
          // Ignore extra taps while another detail visit is already opening or interactive.
          // Closing visits (!isInteractive) stay pass-through so users can open the next post
          // or catch a closing post mid-air immediately.
          if (detailVisits.any { it.controller.isInteractive }) return@GalleryScreen
          focusManager.clearFocus(force = true)
          keyboardController?.hide()
          val post = queryPosts.getOrNull(initialIndex) ?: return@GalleryScreen
          val mediaFile = app.vaultRepository.mediaFileFor(post.sha256, post.extension)

          // Catch an in-flight closing visit for the SAME post mid-air with its exact rect & velocity!
          val existingClosing = detailVisits.lastOrNull {
            !it.controller.isInteractive && it.controller.activeSha == post.sha256
          }
          val startHeroRect = existingClosing?.controller?.heroOverlayRect
            ?: cellRegistry.cellRectFor(post.sha256)
          val startContainerRect = existingClosing?.controller?.containerClipRect
            ?: startHeroRect
          val startCorners = existingClosing?.controller?.containerCornerRadiiPx
            ?: ScreenCornerRadiiPx.Zero
          val startVelocity = existingClosing?.controller?.currentHeroVelocity
            ?: cellRegistry.cellVelocityFor(post.sha256, maxSpeedPxPerSec = maxVelocityPxPerSec)
          if (existingClosing != null) {
            removeVisit(existingClosing)
          }

          val visitId = nextLayerId()
          val controller = DetailVisitController(
            visitId = visitId,
            initialSha = post.sha256,
            initialMediaFile = mediaFile,
            cellRegistry = cellRegistry,
            scope = scope,
            dismissThresholdPx = dismissThresholdPx,
            edgeGuardPx = edgeGuardPx,
            minDragCornerPx = minDragCornerPx,
            maxVelocityPxPerSec = maxVelocityPxPerSec,
            initialHeroRect = startHeroRect,
            initialContainerRect = startContainerRect,
            initialCorners = startCorners,
            initialHeroVelocity = startVelocity,
            onStartClosing = { syncHasInteractiveChild() },
          )
          cellRegistry.activeVisits.add(controller)
          detailVisits.add(
            DetailVisitEntry(
              id = visitId,
              posts = queryPosts,
              initialIndex = initialIndex,
              controller = controller,
            ),
          )
          syncHasInteractiveChild()
        },
        onOpenImport = onOpenImport,
        onOpenSettings = onOpenSettings,
        onOpenAutoTagSettings = onOpenAutoTagSettings,
        onBack = onBackLayer,
      )

      // Mounted in chronological insertion order so newer visits (both opaque detail page AND hero
      // image) always have strictly higher z-index than older closing visits.
      detailVisits.forEach { visit ->
        key(visit.id) {
          val isVisitTopInteractive = isTopLayer && visit.id == topInteractiveVisitId
          CompositionLocalProvider(LocalDetailVisitController provides visit.controller) {
            PostDetailPagerScreen(
              initialPosts = visit.posts,
              initialIndex = visit.initialIndex,
              isTopLayer = isVisitTopInteractive,
              repository = app.vaultRepository,
              autoTagManager = app.autoTagManager,
              onBack = { removeVisit(visit) },
              onTagClick = onPushTagSearch,
              onOpenAutoTagSettings = onOpenAutoTagSettings,
              onCurrentPageChanged = { pageIndex, _ ->
                if (visit.controller.isInteractive) {
                  val visible = gridState.layoutInfo.visibleItemsInfo.any { it.index == pageIndex }
                  if (!visible) {
                    scope.launch { gridState.scrollToItem(pageIndex) }
                  }
                }
              },
            )
          }
        }
      }
    }
  }
}
