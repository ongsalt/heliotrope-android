package lt.ongsa.heliotrope.android

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.ui.detail.PostDetailScreen
import lt.ongsa.heliotrope.android.ui.gallery.GalleryScreen
import lt.ongsa.heliotrope.android.ui.importer.ImportScreen
import lt.ongsa.heliotrope.android.ui.importer.IncomingSharePayload
import lt.ongsa.heliotrope.android.ui.tags.TagsScreen
import lt.ongsa.heliotrope.android.ui.transition.HeroFlightOverlay
import lt.ongsa.heliotrope.android.ui.transition.LocalHeroTransitionController
import lt.ongsa.heliotrope.android.ui.transition.rememberHeroTransitionController
import lt.ongsa.heliotrope.android.ui.vault.VaultSettingsScreen

private data class DetailSession(
  val sha256: String,
  val extension: String = "",
  val width: Int = 0,
  val height: Int = 0,
  val visitId: Long = System.nanoTime(),
)

private sealed interface SecondaryScreen {
  data class Import(val sessionId: Long) : SecondaryScreen
  data object Tags : SecondaryScreen
  data object VaultSettings : SecondaryScreen
}

@Composable
fun MainNavigation(
  app: HeliotropeApp,
  incomingShare: IncomingSharePayload?,
  onConsumeIncomingShare: () -> Unit,
) {
  val heroController = rememberHeroTransitionController()
  val revision by app.vaultRepository.revision.collectAsState()

  var activeGalleryFilters by remember { mutableStateOf<List<SearchFilter>>(emptyList()) }
  var activeDetail by remember { mutableStateOf<DetailSession?>(null) }
  var secondaryScreen by remember { mutableStateOf<SecondaryScreen?>(null) }
  var activeShareForImport by remember { mutableStateOf<IncomingSharePayload?>(null) }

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
    heroController.clearImmediately()
    activeDetail = null
    secondaryScreen = SecondaryScreen.Import(sessionId = payload.id)
  }

  BackHandler(enabled = secondaryScreen != null) {
    if (secondaryScreen is SecondaryScreen.Import) {
      activeShareForImport = null
    }
    secondaryScreen = null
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
      // Layer 1: Permanent live Gallery root (preserves scroll, cell bounds, and instant interaction).
      GalleryScreen(
        repository = app.vaultRepository,
        activeFilters = activeGalleryFilters,
        onActiveFiltersChange = { activeGalleryFilters = it },
        onOpenPost = { post ->
          val mediaFile = app.vaultRepository.mediaFileFor(post.sha256, post.extension)
          heroController.openPost(
            sha256 = post.sha256,
            mediaFile = mediaFile,
            onPushRoute = {
              activeDetail = DetailSession(
                sha256 = post.sha256,
                extension = post.extension,
                width = post.width,
                height = post.height,
              )
            },
          )
        },
        onOpenImport = {
          heroController.clearImmediately()
          activeDetail = null
          activeShareForImport = null
          secondaryScreen = SecondaryScreen.Import(sessionId = System.nanoTime())
        },
        onOpenTags = {
          heroController.clearImmediately()
          activeDetail = null
          secondaryScreen = SecondaryScreen.Tags
        },
        onOpenVaultSettings = {
          heroController.clearImmediately()
          activeDetail = null
          secondaryScreen = SecondaryScreen.VaultSettings
        },
      )

      // Layer 2a: Non-interactive exiting backdrop scrim so Back-button dismiss fades cleanly
      // without keeping PostDetail mounted or blocking a single tap on the Gallery!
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

      // Layer 2b: Active PostDetail overlay (unmounts cleanly on Frame 0 of dismiss).
      activeDetail?.let { detail ->
        key(detail.visitId) {
          PostDetailScreen(
            sha256 = detail.sha256,
            initialExtension = detail.extension,
            initialWidth = detail.width,
            initialHeight = detail.height,
            repository = app.vaultRepository,
            onBack = {
              if (activeDetail?.visitId == detail.visitId) {
                activeDetail = null
              }
            },
            onTagClick = { tag ->
              heroController.clearImmediately()
              activeDetail = null
              activeGalleryFilters = listOf(SearchFilter.ByTag(tag))
            },
          )
        }
      }

      // Layer 3: Unclipped concurrent hero flight layer (remeasure-to-bounds, zero recomposition).
      HeroFlightOverlay(controller = heroController)

      // Layer 4: Secondary tool screens (Import, Tags, Vault Settings).
      AnimatedContent(
        targetState = secondaryScreen,
        transitionSpec = {
          fadeIn(tween(180)) togetherWith fadeOut(tween(150))
        },
        label = "secondary_screen",
      ) { screen ->
        when (screen) {
          null -> Unit
          is SecondaryScreen.Import -> {
            ImportScreen(
              sessionId = screen.sessionId,
              repository = app.vaultRepository,
              sourceExtractors = app.sourceExtractors,
              initialShare = activeShareForImport?.takeIf { it.id == screen.sessionId },
              onBack = {
                activeShareForImport = null
                secondaryScreen = null
              },
              onSaved = { savedShas ->
                activeShareForImport = null
                secondaryScreen = null
                if (savedShas.size == 1) {
                  activeDetail = DetailSession(sha256 = savedShas.first())
                }
              },
            )
          }

          SecondaryScreen.Tags -> {
            TagsScreen(
              repository = app.vaultRepository,
              onBack = { secondaryScreen = null },
              onSelectTag = { tag ->
                activeGalleryFilters = listOf(SearchFilter.ByTag(tag))
                secondaryScreen = null
              },
            )
          }

          SecondaryScreen.VaultSettings -> {
            VaultSettingsScreen(
              repository = app.vaultRepository,
              safPortability = app.safPortability,
              sourceExtractors = app.sourceExtractors,
              onBack = { secondaryScreen = null },
            )
          }
        }
      }
    }
  }
}
