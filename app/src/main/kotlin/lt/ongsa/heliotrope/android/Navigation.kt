package lt.ongsa.heliotrope.android

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.ui.detail.PostDetailScreen
import lt.ongsa.heliotrope.android.ui.gallery.GalleryScreen
import lt.ongsa.heliotrope.android.ui.importer.ImportScreen
import lt.ongsa.heliotrope.android.ui.importer.IncomingSharePayload
import lt.ongsa.heliotrope.android.ui.tags.TagsScreen
import lt.ongsa.heliotrope.android.ui.transition.LocalZoomTransitionRegistry
import lt.ongsa.heliotrope.android.ui.transition.ZoomDetailSceneStrategy
import lt.ongsa.heliotrope.android.ui.transition.ZoomTransitionRegistry
import lt.ongsa.heliotrope.android.ui.transition.zoomDetailOverlayMetadata
import lt.ongsa.heliotrope.android.ui.vault.VaultSettingsScreen

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MainNavigation(
  app: HeliotropeApp,
  incomingShare: IncomingSharePayload?,
  onConsumeIncomingShare: () -> Unit,
) {
  val backStack = rememberNavBackStack(GalleryRoute)
  val revision by app.vaultRepository.revision.collectAsState()
  var activeGalleryFilters by remember { mutableStateOf<List<SearchFilter>>(emptyList()) }
  var activeShareForImport by remember { mutableStateOf<IncomingSharePayload?>(null) }
  val zoomRegistry = remember { ZoomTransitionRegistry() }
  val zoomSceneStrategy = remember { ZoomDetailSceneStrategy<androidx.navigation3.runtime.NavKey>() }

  // Keep active tag filter chips fresh whenever a tag is renamed, re-namespaced, or deleted.
  LaunchedEffect(revision) {
    if (activeGalleryFilters.any { it is SearchFilter.ByTag }) {
      activeGalleryFilters = activeGalleryFilters.mapNotNull { filter ->
        when (filter) {
          is SearchFilter.ByTag -> app.vaultRepository.getTagById(filter.tag.id)?.let(SearchFilter::ByTag)
          is SearchFilter.ByTerm -> filter
        }
      }
    }
  }

  LaunchedEffect(incomingShare?.id) {
    val payload = incomingShare ?: return@LaunchedEffect
    activeShareForImport = payload
    onConsumeIncomingShare()
    if (backStack.lastOrNull() is ImportRoute) {
      backStack.removeLastOrNull()
    }
    backStack.add(ImportRoute(sessionId = payload.id))
  }

  CompositionLocalProvider(LocalZoomTransitionRegistry provides zoomRegistry) {
    SharedTransitionLayout {
      NavDisplay(
        backStack = backStack,
        onBack = {
          if (backStack.size > 1) backStack.removeLastOrNull()
        },
        sceneStrategies = listOf(zoomSceneStrategy),
        sharedTransitionScope = this@SharedTransitionLayout,
        transitionSpec = {
          fadeIn(tween(180)) togetherWith fadeOut(tween(140))
        },
        popTransitionSpec = {
          fadeIn(tween(160)) togetherWith fadeOut(tween(140))
        },
        entryProvider = entryProvider {
          entry<GalleryRoute> {
            GalleryScreen(
              repository = app.vaultRepository,
              activeFilters = activeGalleryFilters,
              onActiveFiltersChange = { activeGalleryFilters = it },
              onOpenPost = { post ->
                backStack.add(
                  PostDetailRoute(
                    sha256 = post.sha256,
                    extension = post.extension,
                    width = post.width,
                    height = post.height,
                  ),
                )
              },
              onOpenImport = {
                activeShareForImport = null
                backStack.add(ImportRoute(sessionId = System.nanoTime()))
              },
              onOpenTags = { backStack.add(TagsRoute) },
              onOpenVaultSettings = { backStack.add(VaultSettingsRoute) },
            )
          }

          entry<PostDetailRoute>(metadata = zoomDetailOverlayMetadata()) { route ->
            PostDetailScreen(
              sha256 = route.sha256,
              initialExtension = route.extension,
              initialWidth = route.width,
              initialHeight = route.height,
              repository = app.vaultRepository,
              onBack = { backStack.removeLastOrNull() },
              onTagClick = { tag ->
                zoomRegistry.activeDetailSha256 = null
                zoomRegistry.detailVisibility = 0f
                activeGalleryFilters = listOf(SearchFilter.ByTag(tag))
                while (backStack.size > 1) backStack.removeLastOrNull()
              },
            )
          }

          entry<ImportRoute> { route ->
            ImportScreen(
              sessionId = route.sessionId,
              repository = app.vaultRepository,
              sourceExtractors = app.sourceExtractors,
              initialShare = activeShareForImport?.takeIf { it.id == route.sessionId },
              onBack = {
                activeShareForImport = null
                backStack.removeLastOrNull()
              },
              onSaved = { savedShas ->
                activeShareForImport = null
                backStack.removeLastOrNull()
                if (savedShas.size == 1) {
                  backStack.add(PostDetailRoute(sha256 = savedShas.first()))
                }
              },
            )
          }

          entry<TagsRoute> {
            TagsScreen(
              repository = app.vaultRepository,
              onBack = { backStack.removeLastOrNull() },
              onSelectTag = { tag ->
                activeGalleryFilters = listOf(SearchFilter.ByTag(tag))
                while (backStack.size > 1) backStack.removeLastOrNull()
              },
            )
          }

          entry<VaultSettingsRoute> {
            VaultSettingsScreen(
              repository = app.vaultRepository,
              safPortability = app.safPortability,
              sourceExtractors = app.sourceExtractors,
              onBack = { backStack.removeLastOrNull() },
            )
          }
        },
      )
    }
  }
}
