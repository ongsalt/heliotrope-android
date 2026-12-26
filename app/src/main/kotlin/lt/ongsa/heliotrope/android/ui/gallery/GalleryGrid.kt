package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.ui.transition.LocalHeroTransitionController
import lt.ongsa.heliotrope.android.ui.transition.buildThumbnailImageRequest

@Composable
fun GalleryGrid(
  posts: List<PostSummary>,
  repository: VaultRepository,
  onOpenPost: (index: Int, post: PostSummary) -> Unit,
  modifier: Modifier = Modifier,
  gridState: LazyGridState = rememberLazyGridState(),
  minColumnWidth: Dp = 120.dp,
  bottomContentPadding: Dp = 88.dp,
) {
  val context = LocalContext.current
  val heroController = LocalHeroTransitionController.current

  LazyVerticalGrid(
    columns = GridCells.Adaptive(minSize = minColumnWidth),
    state = gridState,
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 2.dp, end = 2.dp, top = 2.dp, bottom = bottomContentPadding),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    itemsIndexed(posts, key = { _, post -> post.sha256 }) { index, post ->
      val file = remember(post.sha256, post.extension) {
        repository.mediaFileFor(post.sha256, post.extension)
      }
      val request = remember(file, post.sha256) {
        buildThumbnailImageRequest(context, file, post.sha256)
      }
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(1f)
          .onGloballyPositioned { coords ->
            heroController?.registerCellBounds(post.sha256, coords)
          }
          .background(MaterialTheme.colorScheme.surfaceVariant)
          .clickable { onOpenPost(index, post) },
      ) {
        AsyncImage(
          model = request,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
              alpha = if (heroController?.shouldHideGalleryCell(post.sha256) == true) 0f else 1f
            },
        )
      }
    }
  }
}
