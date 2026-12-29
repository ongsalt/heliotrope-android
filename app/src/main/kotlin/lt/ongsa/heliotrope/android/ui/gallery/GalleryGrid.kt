package lt.ongsa.heliotrope.android.ui.gallery

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.ui.components.LocalThumbnailImage
import lt.ongsa.heliotrope.android.ui.transition.LocalGalleryCellRegistry
import lt.ongsa.heliotrope.android.ui.transition.captureHeroLayer

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryGrid(
  posts: List<PostSummary>,
  repository: VaultRepository,
  onOpenPost: (index: Int, post: PostSummary) -> Unit,
  modifier: Modifier = Modifier,
  gridState: LazyGridState = rememberLazyGridState(),
  minColumnWidth: Dp = 120.dp,
  bottomContentPadding: Dp = 88.dp,
  selectionMode: Boolean = false,
  selectedShas: Set<String> = emptySet(),
  onToggleSelection: (PostSummary) -> Unit = {},
  onLongPressPost: (PostSummary) -> Unit = {},
) {
  val haptic = LocalHapticFeedback.current
  val cellRegistry = LocalGalleryCellRegistry.current

  LazyVerticalGrid(
    columns = GridCells.Adaptive(minSize = minColumnWidth),
    state = gridState,
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(top = 2.dp, bottom = bottomContentPadding),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    itemsIndexed(posts, key = { _, post -> post.sha256 }) { index, post ->
      val file = remember(post.sha256, post.extension) {
        repository.mediaFileFor(post.sha256, post.extension)
      }
      val isSelected = selectionMode && post.sha256 in selectedShas

      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(1f)
          .onGloballyPositioned { coords ->
            cellRegistry?.registerCellBounds(post.sha256, coords)
          }
          .background(
            if (isSelected) {
              MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
            } else {
              MaterialTheme.colorScheme.surfaceVariant
            },
          )
          // No platform RippleDrawable on thumbnail cells: an active RenderNodeAnimator triggers
          // RenderThread's early mFrameCallbackTask (~0.5-1.8ms), pre-empting Frame 1 of the hero
          // open animation and dropping it with "Frame skipped: AlreadyDrawn".
          .combinedClickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = {
              if (selectionMode) {
                onToggleSelection(post)
              } else {
                onOpenPost(index, post)
              }
            },
            onLongClick = {
              haptic.performHapticFeedback(HapticFeedbackType.LongPress)
              if (selectionMode) {
                onToggleSelection(post)
              } else {
                onLongPressPost(post)
              }
            },
          ),
      ) {
        val imageMod = if (selectionMode) {
          val insetDp by animateDpAsState(targetValue = if (isSelected) 6.dp else 0.dp, label = "cellInset")
          val cornerDp by animateDpAsState(targetValue = if (isSelected) 10.dp else 0.dp, label = "cellCorner")
          val imageShape = RoundedCornerShape(cornerDp)
          Modifier
            .fillMaxSize()
            .padding(insetDp)
            .clip(imageShape)
            .then(
              if (isSelected) {
                Modifier.border(2.dp, MaterialTheme.colorScheme.primary, imageShape)
              } else {
                Modifier
              },
            )
        } else {
          Modifier.fillMaxSize()
        }
        LocalThumbnailImage(
          sha256 = post.sha256,
          mediaFile = file,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = imageMod
            .graphicsLayer {
              alpha = if (cellRegistry?.shouldHideGalleryCell(post.sha256) == true) 0f else 1f
            }
            .captureHeroLayer { snapshot ->
              cellRegistry?.registerCellLayer(post.sha256, snapshot)
            },
        )

        if (selectionMode) {
          Box(
            modifier = Modifier
              .align(Alignment.TopStart)
              .padding(6.dp)
              .size(22.dp)
              .clip(CircleShape)
              .background(
                if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.35f),
              )
              .border(
                width = 1.5.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.9f),
                shape = CircleShape,
              ),
            contentAlignment = Alignment.Center,
          ) {
            if (isSelected) {
              Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Selected",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(14.dp),
              )
            }
          }
        }
      }
    }
  }
}
