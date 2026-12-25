package lt.ongsa.heliotrope.android.ui.transition

import android.content.Context
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.geometry.Rect
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Scale
import coil3.size.Size
import java.io.File
import kotlin.math.abs

fun thumbnailCacheKey(sha256: String): String = "heliotrope_thumb_$sha256"

fun heroImageCacheKey(sha256: String): String = "heliotrope_hero_$sha256"

/**
 * Shared Coil [ImageRequest] for Gallery thumbnails.
 * Uses `Scale.FILL` so the decoded bitmap retains the full uncropped aspect ratio of the original
 * image while keeping memory low, letting GPU `ContentScale.Crop` crop cleanly without baking
 * a square crop into the cached placeholder used during hero flights.
 */
fun buildThumbnailImageRequest(
  context: Context,
  mediaFile: File,
  sha256: String,
): ImageRequest = ImageRequest.Builder(context)
  .data(mediaFile)
  .memoryCacheKey(thumbnailCacheKey(sha256))
  .size(Size(512, 512))
  .scale(Scale.FILL)
  .crossfade(false)
  .build()

/**
 * Shared Coil [ImageRequest] used by BOTH [HeroFlightOverlay] and [PostDetailHeroImage].
 *
 * Pinning a fixed decode size (`1600x1600` FIT) + explicit `memoryCacheKey` + `crossfade(false)`
 * prevents Coil from re-decoding as the overlay remeasures its bounds and guarantees a zero-flash,
 * synchronous memory-cache hit on every overlay <-> detail handoff.
 */
fun buildHeroImageRequest(
  context: Context,
  mediaFile: File,
  sha256: String,
): ImageRequest = ImageRequest.Builder(context)
  .data(mediaFile)
  .memoryCacheKey(heroImageCacheKey(sha256))
  .placeholderMemoryCacheKey(thumbnailCacheKey(sha256))
  .size(Size(1600, 1600))
  .scale(Scale.FIT)
  .crossfade(false)
  .build()

/**
 * Responsive spring tuned so open/close/snap-back visibly carry 2D finger fling momentum
 * into a smooth parabolic arc (similar to SwiftUI zoomTransition / iOS Photos).
 */
val HeroOpenSpring: SpringSpec<Rect> = spring(
  dampingRatio = 0.88f,
  stiffness = 430f,
)

val HeroCloseSpring: SpringSpec<Rect> = spring(
  dampingRatio = 0.86f,
  stiffness = 370f,
)

val HeroSnapBackSpring: SpringSpec<Rect> = spring(
  dampingRatio = 0.88f,
  stiffness = 430f,
)

/**
 * Decides whether releasing a horizontal (left or right) swipe-dismiss gesture should commit pop
 * vs spring back.
 */
fun shouldCommitHorizontalSwipeDismiss(
  dx: Float,
  velocityX: Float,
  dismissThresholdPx: Float,
): Boolean {
  if (dx == 0f) return false
  val direction = if (dx < 0f) -1f else 1f
  // Explicit flick back toward center cancels dismiss even if past distance threshold.
  if (velocityX * direction < -450f) return false
  val fraction = (abs(dx) / dismissThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
  return fraction >= 0.22f || (velocityX * direction) > 650f
}
