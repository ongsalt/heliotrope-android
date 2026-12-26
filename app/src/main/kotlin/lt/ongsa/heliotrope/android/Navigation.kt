package lt.ongsa.heliotrope.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.ui.detail.PostDetailPagerScreen
import lt.ongsa.heliotrope.android.ui.detail.PostDetailScreen
import lt.ongsa.heliotrope.android.ui.gallery.GalleryScreen
import lt.ongsa.heliotrope.android.ui.importer.ImportScreen
import lt.ongsa.heliotrope.android.ui.importer.IncomingSharePayload
import lt.ongsa.heliotrope.android.ui.tags.TagsScreen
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
  ) : NavLayer

  data class Import(
    override val id: Long = nextLayerId(),
    val sessionId: Long,
  ) : NavLayer

  data class Tags(
    override val id: Long = nextLayerId(),
  ) : NavLayer

  data class VaultSettings(
    override val id: Long = nextLayerId(),
  ) : NavLayer

  data class StandalonePost(
    override val id: Long = nextLayerId(),
    val sha256: String,
  ) : NavLayer
}

@Composable
fun MainNavigation(
  app: HeliotropeApp,
  incomingShare: IncomingSharePayload?,
  onConsumeIncomingShare: () -> Unit,
) {
  val stack = remember { mutableStateListOf<NavLayer>(NavLayer.Gallery()) }
  var activeShareForImport by remember { mutableStateOf<IncomingSharePayload?>(null) }

  fun popLayer(layerId: Long) {
    if (stack.size <= 1) return
    val idx = stack.indexOfLast { it.id == layerId }
    if (idx > 0) stack.removeAt(idx)
  }

  fun pushTagSearch(tag: TagEntity) {
    stack.add(NavLayer.Gallery(initialFilters = listOf(SearchFilter.ByTag(tag))))
  }

  LaunchedEffect(incomingShare?.id) {
    val payload = incomingShare ?: return@LaunchedEffect
    activeShareForImport = payload
    onConsumeIncomingShare()
    if (stack.lastOrNull() is NavLayer.Import) {
      stack.removeAt(stack.lastIndex)
    }
    stack.add(NavLayer.Import(sessionId = payload.id))
  }

  Box(modifier = Modifier.fillMaxSize()) {
    stack.forEachIndexed { index, layer ->
      val isTopLayer = index == stack.lastIndex
      key(layer.id) {
        when (layer) {
          is NavLayer.Gallery -> {
            if (index == 0) {
              GalleryLayerHost(
                app = app,
                initialFilters = layer.initialFilters,
                isTopLayer = isTopLayer,
                onBackLayer = null,
                onPushTagSearch = ::pushTagSearch,
                onOpenImport = {
                  activeShareForImport = null
                  stack.add(NavLayer.Import(sessionId = System.nanoTime()))
                },
                onOpenTags = { stack.add(NavLayer.Tags()) },
                onOpenVaultSettings = { stack.add(NavLayer.VaultSettings()) },
              )
            } else {
              var hasDetailOpen by remember { mutableStateOf(false) }
              PushLayerContainer(
                isTopLayer = isTopLayer,
                childHandlesBack = hasDetailOpen,
                onPopped = { popLayer(layer.id) },
              ) { requestPop ->
                GalleryLayerHost(
                  app = app,
                  initialFilters = layer.initialFilters,
                  isTopLayer = isTopLayer,
                  onBackLayer = requestPop,
                  onDetailOpenChanged = { hasDetailOpen = it },
                  onPushTagSearch = ::pushTagSearch,
                  onOpenImport = {
                    activeShareForImport = null
                    stack.add(NavLayer.Import(sessionId = System.nanoTime()))
                  },
                  onOpenTags = { stack.add(NavLayer.Tags()) },
                  onOpenVaultSettings = { stack.add(NavLayer.VaultSettings()) },
                )
              }
            }
          }

          is NavLayer.Import -> {
            PushLayerContainer(
              isTopLayer = isTopLayer,
              childHandlesBack = false,
              onPopped = {
                activeShareForImport = null
                popLayer(layer.id)
              },
            ) { requestPop ->
              ImportScreen(
                sessionId = layer.sessionId,
                repository = app.vaultRepository,
                sourceExtractors = app.sourceExtractors,
                initialShare = activeShareForImport?.takeIf { it.id == layer.sessionId },
                onBack = requestPop,
                onSaved = { savedShas ->
                  activeShareForImport = null
                  popLayer(layer.id)
                  if (savedShas.size == 1) {
                    stack.add(NavLayer.StandalonePost(sha256 = savedShas.first()))
                  }
                },
              )
            }
          }

          is NavLayer.Tags -> {
            PushLayerContainer(
              isTopLayer = isTopLayer,
              childHandlesBack = false,
              onPopped = { popLayer(layer.id) },
            ) { requestPop ->
              TagsScreen(
                repository = app.vaultRepository,
                onBack = requestPop,
                onSelectTag = ::pushTagSearch,
              )
            }
          }

          is NavLayer.VaultSettings -> {
            PushLayerContainer(
              isTopLayer = isTopLayer,
              childHandlesBack = false,
              onPopped = { popLayer(layer.id) },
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
              isTopLayer = isTopLayer,
              childHandlesBack = false,
              onPopped = { popLayer(layer.id) },
            ) { requestPop ->
              PostDetailScreen(
                sha256 = layer.sha256,
                isTopLayer = isTopLayer,
                repository = app.vaultRepository,
                onBack = requestPop,
                onTagClick = ::pushTagSearch,
              )
            }
          }
        }
      }
    }
  }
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
  isTopLayer: Boolean,
  onBackLayer: (() -> Unit)?,
  onDetailOpenChanged: (Boolean) -> Unit = {},
  onPushTagSearch: (TagEntity) -> Unit,
  onOpenImport: () -> Unit,
  onOpenTags: () -> Unit,
  onOpenVaultSettings: () -> Unit,
) {
  val cellRegistry = remember { GalleryCellRegistry() }
  val screenCorners = rememberScreenCornerRadiiPx()
  cellRegistry.screenCorners = screenCorners

  val detailVisits = remember { mutableStateListOf<DetailVisitEntry>() }
  val gridState = rememberLazyGridState()
  val scope = rememberCoroutineScope()
  val density = LocalDensity.current
  val dismissThresholdPx = with(density) { 220.dp.toPx() }
  val edgeGuardPx = with(density) { 28.dp.toPx() }
  val minDragCornerPx = with(density) { 28.dp.toPx() }
  val maxVelocityPxPerSec = with(density) { 2800.dp.toPx() }

  val revision by app.vaultRepository.revision.collectAsState()
  var activeFilters by remember { mutableStateOf(initialFilters) }

  val topInteractiveVisitId = detailVisits.lastOrNull { it.controller.isInteractive }?.id
  LaunchedEffect(topInteractiveVisitId != null) {
    onDetailOpenChanged(topInteractiveVisitId != null)
  }

  // Keep active tag filter chips fresh whenever a tag is renamed, re-namespaced, or deleted.
  LaunchedEffect(revision) {
    if (activeFilters.any { it is SearchFilter.ByTag }) {
      activeFilters = activeFilters.mapNotNull { filter ->
        when (filter) {
          is SearchFilter.ByTag -> app.vaultRepository.getTagById(filter.tag.id)?.let(SearchFilter::ByTag)
          is SearchFilter.ByTerm -> filter
        }
      }
    }
  }

  fun removeVisit(visit: DetailVisitEntry) {
    visit.controller.cancelAll()
    detailVisits.removeAll { it.id == visit.id }
    cellRegistry.activeVisits.remove(visit.controller)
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
        repository = app.vaultRepository,
        activeFilters = activeFilters,
        onActiveFiltersChange = { activeFilters = it },
        gridState = gridState,
        onOpenPost = { queryPosts, initialIndex ->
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
          val startVelocity = existingClosing?.controller?.currentHeroVelocity ?: Rect.Zero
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
        },
        onOpenImport = onOpenImport,
        onOpenTags = onOpenTags,
        onOpenVaultSettings = onOpenVaultSettings,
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
              onBack = { removeVisit(visit) },
              onTagClick = onPushTagSearch,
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
