package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import coil3.compose.AsyncImage
import java.io.File
import kotlin.math.roundToInt

/**
 * Per-visit hero flight layer rendered directly inside its owning visit's outer clipped card
 * (`Layer A`), above `Layer B` (`PostDetailPagerScreen`) and strictly below any newer visits.
 *
 * Inheriting `Layer A`'s screen-corner-aware rounded outline clip guarantees the hero image never
 * pokes past rounded display/card corners while reading animated rects purely in layout phase.
 */
@Composable
fun VisitHeroOverlay(
  controller: DetailVisitController,
  modifier: Modifier = Modifier,
) {
  val mediaFile = controller.activeMediaFile
  if (!controller.isHeroOverlayVisible || mediaFile == null) return

  Box(
    modifier = modifier
      .fillMaxSize()
      .drawWithContent {
        val clipTopPx = controller.overlayClipTopPx
        if (clipTopPx != null) {
          clipRect(top = clipTopPx) {
            this@drawWithContent.drawContent()
          }
        } else {
          drawContent()
        }
      },
  ) {
    HeroFlightCard(
      sha256 = controller.activeSha,
      mediaFile = mediaFile,
      readRect = { controller.heroOverlayRect },
    )
  }
}

@Composable
private fun HeroFlightCard(
  sha256: String,
  mediaFile: File,
  readRect: () -> Rect?,
) {
  val context = LocalContext.current
  val request = remember(mediaFile, sha256) {
    buildHeroImageRequest(context, mediaFile, sha256)
  }

  // Report the parent viewport size so Compose never clamps & auto-centers oversized heroes
  // (e.g. tall portrait images taller than a split-screen window), while measuring the inner
  // AsyncImage at exact unclipped `Constraints.fixed(w, h)`!
  Box(
    modifier = Modifier.layout { measurable, constraints ->
      val rect = readRect()
      val w = rect?.width?.roundToInt()?.coerceAtLeast(0) ?: 0
      val h = rect?.height?.roundToInt()?.coerceAtLeast(0) ?: 0
      val placeable = measurable.measure(Constraints.fixed(w, h))
      layout(constraints.maxWidth, constraints.maxHeight) {
        if (rect != null && w > 0 && h > 0) {
          placeable.place(rect.left.roundToInt(), rect.top.roundToInt())
        }
      }
    },
  ) {
    AsyncImage(
      model = request,
      contentDescription = null,
      contentScale = ContentScale.Crop,
      modifier = Modifier.fillMaxSize(),
    )
  }
}
