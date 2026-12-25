package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import java.io.File
import kotlin.math.roundToInt

/**
 * Unclipped root-level flight layer rendered directly above `NavDisplay`.
 *
 * Reads animated rects, alphas, corner radii, and shadows strictly inside layout/draw lambdas
 * so neither [HeroFlightOverlay] nor Coil's [AsyncImage] recomposes while animating.
 */
@Composable
fun HeroFlightOverlay(
  controller: HeroTransitionController,
  modifier: Modifier = Modifier,
) {
  val closingFlights = controller.closingFlights
  val activeHero = controller.activeHero
  val hasActiveOverlay = activeHero != null && controller.isOverlayActive

  if (closingFlights.isEmpty() && !hasActiveOverlay) return

  Box(modifier = modifier.fillMaxSize()) {
    // 1. Concurrent closing flights (underneath any newly-opening hero).
    closingFlights.forEach { flight ->
      key(flight.id) {
        val file = flight.mediaFile
        if (file != null) {
          HeroFlightCard(
            sha256 = flight.sha256,
            mediaFile = file,
            readRect = { flight.displayRect },
            readCornerDp = { flight.cornerDp },
            readElevationDp = { flight.elevationDp },
            readAlpha = {
              if (controller.activeHero != null) {
                (1f - controller.chromeAlpha * 0.85f).coerceIn(0f, 1f)
              } else {
                1f
              }
            },
          )
        }
      }
    }

    // 2. Active hero (opening zoom, 2D finger drag, OS predictive back, or snap-back).
    if (hasActiveOverlay && activeHero.mediaFile != null) {
      Box(
        modifier = Modifier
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
          sha256 = activeHero.sha256,
          mediaFile = activeHero.mediaFile,
          readRect = { controller.displayRect },
          readCornerDp = { controller.heroCornerDp },
          readElevationDp = { controller.heroElevationDp },
          readAlpha = { 1f },
        )
      }
    }
  }
}

@Composable
private fun HeroFlightCard(
  sha256: String,
  mediaFile: File,
  readRect: () -> Rect?,
  readCornerDp: () -> Dp,
  readElevationDp: () -> Dp,
  readAlpha: () -> Float,
) {
  val context = LocalContext.current
  val request = remember(mediaFile, sha256) {
    buildHeroImageRequest(context, mediaFile, sha256)
  }

  Box(
    modifier = Modifier
      .layout { measurable, _ ->
        val rect = readRect()
        val w = rect?.width?.roundToInt()?.coerceAtLeast(0) ?: 0
        val h = rect?.height?.roundToInt()?.coerceAtLeast(0) ?: 0
        val placeable = measurable.measure(Constraints.fixed(w, h))
        layout(w, h) {
          if (rect != null && w > 0 && h > 0) {
            placeable.place(rect.left.roundToInt(), rect.top.roundToInt())
          }
        }
      }
      .graphicsLayer {
        val a = readAlpha()
        val corner = readCornerDp()
        val elev = readElevationDp()
        alpha = a
        shape = RoundedCornerShape(corner)
        clip = corner.value > 0.1f
        shadowElevation = if (elev.value > 0.1f) elev.toPx() else 0f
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
