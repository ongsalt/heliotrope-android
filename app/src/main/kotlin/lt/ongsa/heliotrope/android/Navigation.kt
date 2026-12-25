package lt.ongsa.heliotrope.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.ui.detail.PostDetailScreen
import lt.ongsa.heliotrope.android.ui.gallery.GalleryScreen
import lt.ongsa.heliotrope.android.ui.importer.ImportScreen
import lt.ongsa.heliotrope.android.ui.importer.IncomingSharePayload
import lt.ongsa.heliotrope.android.ui.tags.TagsScreen
import lt.ongsa.heliotrope.android.ui.vault.VaultSettingsScreen

@Composable
fun MainNavigation(
  app: HeliotropeApp,
  incomingShare: IncomingSharePayload?,
  onConsumeIncomingShare: () -> Unit,
) {
  val backStack = rememberNavBackStack(GalleryRoute)
  var activeGalleryTags by remember { mutableStateOf<List<Tag>>(emptyList()) }
  var activeShareForImport by remember { mutableStateOf<IncomingSharePayload?>(null) }

  LaunchedEffect(incomingShare?.id) {
    val payload = incomingShare ?: return@LaunchedEffect
    activeShareForImport = payload
    onConsumeIncomingShare()
    // Ensure we land directly on ImportRoute for any Share Sheet launch
    if (backStack.lastOrNull() is ImportRoute) {
      backStack.removeLastOrNull()
    }
    backStack.add(ImportRoute(sessionId = payload.id))
  }

  NavDisplay(
    backStack = backStack,
    onBack = {
      if (backStack.size > 1) backStack.removeLastOrNull()
    },
    entryProvider = entryProvider {
      entry<GalleryRoute> {
        GalleryScreen(
          repository = app.vaultRepository,
          selectedTags = activeGalleryTags,
          onSelectedTagsChange = { activeGalleryTags = it },
          onOpenPost = { sha -> backStack.add(PostDetailRoute(sha)) },
          onOpenImport = {
            activeShareForImport = null
            backStack.add(ImportRoute(sessionId = System.nanoTime()))
          },
          onOpenTags = { backStack.add(TagsRoute) },
          onOpenVaultSettings = { backStack.add(VaultSettingsRoute) },
        )
      }

      entry<PostDetailRoute> { route ->
        PostDetailScreen(
          sha256 = route.sha256,
          repository = app.vaultRepository,
          onBack = { backStack.removeLastOrNull() },
          onTagClick = { tag ->
            activeGalleryTags = listOf(tag)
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
              backStack.add(PostDetailRoute(savedShas.first()))
            }
          },
        )
      }

      entry<TagsRoute> {
        TagsScreen(
          repository = app.vaultRepository,
          onBack = { backStack.removeLastOrNull() },
          onSelectTag = { tag ->
            activeGalleryTags = listOf(tag)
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
