package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.toSize
import java.io.File
import kotlin.math.ceil
import lt.ongsa.heliotrope.android.ui.components.LocalHeroImage

/**
 * Per-visit hero flight layer rendered directly inside its owning visit's outer clipped card
 * (`Layer A`), above `Layer B` (`PostDetailPagerScreen`) and strictly below any newer visits.
 *
 * Draws the live captured `GraphicsLayer` from the resting Gallery cell / Detail hero immediately
 * on Frame 0 (zero cache-miss flicker) beneath `LocalHeroImage`, using subpixel placement and
 * draw-phase fractional `inset` + `clipRect` so animating bounds never shimmer on integer pixels.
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
      readCapturedLayer = { controller.capturedHeroLayer },
    )
  }
}

@Composable
private fun HeroFlightCard(
  sha256: String,
  mediaFile: File,
  readRect: () -> Rect?,
  readCapturedLayer: () -> CapturedLayerSnapshot?,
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
        }
        .drawBehind {
          val snapshot = readCapturedLayer() ?: return@drawBehind
          if (snapshot.layer.isReleased || snapshot.size.width <= 0 || snapshot.size.height <= 0) {
            return@drawBehind
          }
          val srcSize = snapshot.size.toSize()
          val factor = ContentScale.Crop.computeScaleFactor(srcSize, size)
          val scaledW = srcSize.width * factor.scaleX
          val scaledH = srcSize.height * factor.scaleY
          val dx = (size.width - scaledW) * 0.5f
          val dy = (size.height - scaledH) * 0.5f
          withTransform({
            translate(dx, dy)
            scale(scaleX = factor.scaleX, scaleY = factor.scaleY, pivot = Offset.Zero)
          }) {
            drawLayer(snapshot.layer)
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
