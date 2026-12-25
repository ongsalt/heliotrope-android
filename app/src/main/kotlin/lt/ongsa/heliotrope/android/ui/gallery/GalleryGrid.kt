package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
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
  onOpenPost: (PostSummary) -> Unit,
  modifier: Modifier = Modifier,
  bottomContentPadding: Dp = 88.dp,
) {
  val context = LocalContext.current
  val heroController = LocalHeroTransitionController.current

  LazyVerticalGrid(
    columns = GridCells.Fixed(3),
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 2.dp, end = 2.dp, top = 2.dp, bottom = bottomContentPadding),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    items(posts, key = { it.sha256 }) { post ->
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
          .clickable { onOpenPost(post) },
      ) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
              alpha = if (heroController?.shouldHideGalleryCell(post.sha256) == true) 0f else 1f
            },
        ) {
          AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
          Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier
              .align(Alignment.BottomEnd)
              .padding(4.dp),
          ) {
            Text(
              text = post.extension.uppercase(),
              style = MaterialTheme.typography.labelSmall,
              fontFamily = FontFamily.Monospace,
              color = Color.White.copy(alpha = 0.85f),
              modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
            )
          }
        }
      }
    }
  }
}
