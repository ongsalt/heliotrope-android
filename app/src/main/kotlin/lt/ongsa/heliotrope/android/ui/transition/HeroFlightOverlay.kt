package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import java.io.File
import kotlin.math.ceil
import lt.ongsa.heliotrope.android.ui.components.LocalHeroImage

/**
 * Per-visit hero flight layer rendered directly inside its owning visit's outer clipped card
 * (`Layer A`), above `Layer B` (`PostDetailPagerScreen`) and strictly below any newer visits.
 *
 * Uses subpixel placement (`translationX`/`translationY`) and draw-phase fractional `inset` +
 * `clipRect` (inspired by `caif`'s `FlightDrawing`) so animating hero bounds never shimmer on
 * integer pixel boundaries during slow spring settle.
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
  // Report the parent viewport size so Compose never clamps & auto-centers oversized heroes
  // (e.g. tall portrait images taller than a split-screen window), while measuring the inner
  // image at ceil(w) x ceil(h) and applying exact subpixel translation + fractional edge clip.
  Box(
    modifier = Modifier.layout { measurable, constraints ->
      val rect = readRect()
      val exactW = rect?.width?.coerceAtLeast(0f) ?: 0f
      val exactH = rect?.height?.coerceAtLeast(0f) ?: 0f
      val ceilW = ceil(exactW).toInt()
      val ceilH = ceil(exactH).toInt()
      val placeable = measurable.measure(Constraints.fixed(ceilW, ceilH))
      layout(constraints.maxWidth, constraints.maxHeight) {
        if (rect != null && ceilW > 0 && ceilH > 0) {
          placeable.placeWithLayer(0, 0) {
            translationX = rect.left
            translationY = rect.top
            clip = false
          }
        }
      }
    },
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .drawWithContent {
          val rect = readRect()
          if (rect != null && rect.width > 0f && rect.height > 0f) {
            val rightInset = (size.width - rect.width).coerceAtLeast(0f)
            val bottomInset = (size.height - rect.height).coerceAtLeast(0f)
            inset(left = 0f, top = 0f, right = rightInset, bottom = bottomInset) {
              clipRect {
                this@drawWithContent.drawContent()
              }
            }
          } else {
            drawContent()
          }
        },
    ) {
      LocalHeroImage(
        sha256 = sha256,
        mediaFile = mediaFile,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    }
  }
}
