package lt.ongsa.heliotrope.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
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
import lt.ongsa.heliotrope.android.ui.transition.HeroFlightOverlay
import lt.ongsa.heliotrope.android.ui.transition.LocalHeroTransitionController
import lt.ongsa.heliotrope.android.ui.transition.PushLayerContainer
import lt.ongsa.heliotrope.android.ui.transition.rememberHeroTransitionController
import lt.ongsa.heliotrope.android.ui.vault.VaultSettingsScreen

private val layerIdGenerator = AtomicLong(1L)
private fun nextLayerId(): Long = layerIdGenerator.getAndIncrement()

private data class DetailSession(
  val posts: List<PostSummary>,
  val initialIndex: Int,
  val visitId: Long = nextLayerId(),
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
 * Self-contained Gallery + PostDetail zoom host.
 * Each pushed Gallery search layer gets its own filters, scroll state, open PostDetail, and
 * [HeroTransitionController] — so clicking a tag inside PostDetail pushes a fresh search layer on
 * top while preserving the exact PostDetail image (and its parent Gallery cell bounds) underneath!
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
  val heroController = rememberHeroTransitionController()
  val gridState = rememberLazyGridState()
  val scope = rememberCoroutineScope()
  val revision by app.vaultRepository.revision.collectAsState()
  var activeFilters by remember { mutableStateOf(initialFilters) }
  var activeDetail by remember { mutableStateOf<DetailSession?>(null) }

  LaunchedEffect(activeDetail != null) {
    onDetailOpenChanged(activeDetail != null)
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

  val bgColor = MaterialTheme.colorScheme.background

  CompositionLocalProvider(LocalHeroTransitionController provides heroController) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .onGloballyPositioned { coords ->
          heroController.rootCoords = coords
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
          heroController.openPost(
            sha256 = post.sha256,
            mediaFile = mediaFile,
            onPushRoute = {
              activeDetail = DetailSession(
                posts = queryPosts,
                initialIndex = initialIndex,
              )
            },
          )
        },
        onOpenImport = onOpenImport,
        onOpenTags = onOpenTags,
        onOpenVaultSettings = onOpenVaultSettings,
        onBack = onBackLayer,
      )

      // Pure visual exit backdrop scrim (zero touch interception on Gallery underneath).
      Box(
        modifier = Modifier
          .fillMaxSize()
          .drawBehind {
            val a = heroController.exitingBackdropAlpha
            if (a > 0.001f) {
              drawRect(color = bgColor, alpha = a)
            }
          },
      )

      activeDetail?.let { detail ->
        key(detail.visitId) {
          PostDetailPagerScreen(
            initialPosts = detail.posts,
            initialIndex = detail.initialIndex,
            isTopLayer = isTopLayer,
            repository = app.vaultRepository,
            onBack = {
              if (activeDetail?.visitId == detail.visitId) {
                activeDetail = null
              }
            },
            onTagClick = onPushTagSearch,
            onCurrentPageChanged = { pageIndex, _ ->
              // Keep the underlying Gallery cell scrolled into view so dismissing from any paged
              // image flies straight back into its exact cell!
              val visible = gridState.layoutInfo.visibleItemsInfo.any { it.index == pageIndex }
              if (!visible) {
                scope.launch { gridState.scrollToItem(pageIndex) }
              }
            },
          )
        }
      }

      HeroFlightOverlay(controller = heroController)
    }
  }
}
