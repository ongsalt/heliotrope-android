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
import lt.ongsa.heliotrope.android.data.storage.VaultThumbnailKey

fun thumbnailCacheKey(sha256: String): String = "heliotrope_thumb_$sha256"

fun heroImageCacheKey(sha256: String): String = "heliotrope_hero_$sha256"

/**
 * Shared Coil [ImageRequest] for Gallery thumbnails backed by [VaultThumbnailFetcher] and the
 * persistent WebP thumbnail disk cache.
 *
 * Uses `Size.ORIGINAL` because the cached `.webp` is already pre-scaled to 512px short-side
 * (retaining full uncropped aspect ratio), avoiding redundant Coil rescaling while giving
 * [HeroFlightOverlay] an instant memory-cache placeholder with zero crop mismatch.
 */
fun buildThumbnailImageRequest(
  context: Context,
  mediaFile: File,
  sha256: String,
): ImageRequest = ImageRequest.Builder(context)
  .data(VaultThumbnailKey(sha256 = sha256, mediaFile = mediaFile))
  .memoryCacheKey(thumbnailCacheKey(sha256))
  .size(Size.ORIGINAL)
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
private val HeroRectVisibilityThreshold = Rect(0.05f, 0.05f, 0.05f, 0.05f)

val HeroOpenSpring: SpringSpec<Rect> = spring(
  dampingRatio = 0.88f,
  stiffness = 430f,
  visibilityThreshold = HeroRectVisibilityThreshold,
)

val HeroCloseSpring: SpringSpec<Rect> = spring(
  dampingRatio = 0.86f,
  stiffness = 370f,
  visibilityThreshold = HeroRectVisibilityThreshold,
)

val HeroSnapBackSpring: SpringSpec<Rect> = spring(
  dampingRatio = 0.88f,
  stiffness = 430f,
  visibilityThreshold = HeroRectVisibilityThreshold,
)

/** Matching scalar springs for full-page stack slide transitions (same feel as hero springs). */
val PageSlideEnterSpring: SpringSpec<Float> = spring(
  dampingRatio = 0.88f,
  stiffness = 430f,
  visibilityThreshold = 0.05f,
)

val PageSlidePopSpring: SpringSpec<Float> = spring(
  dampingRatio = 0.86f,
  stiffness = 370f,
  visibilityThreshold = 0.05f,
)

/**
 * Decides whether releasing a downward hero pull-to-dismiss gesture should commit pop vs spring back.
 * Note: [dismissThresholdPx] is `220.dp` (not full screen height), so `0.32f` is ~`70.dp`.
 */
fun shouldCommitHeroPullDownDismiss(
  dy: Float,
  velocityY: Float,
  dismissThresholdPx: Float,
): Boolean {
  if (dy <= 0f || dismissThresholdPx <= 0f) return false
  // Explicit flick back upward cancels dismiss even if past distance threshold.
  if (velocityY < -450f) return false
  val fraction = dy / dismissThresholdPx
  return fraction >= 0.32f || (fraction >= 0.10f && velocityY > 950f)
}

/**
 * Decides whether releasing a full-page rightward slide gesture should pop the pushed screen.
 * Requires dragging past 40% of the page width (when stopped) or a deliberate rightward flick.
 */
fun shouldCommitPageSlideDismiss(
  offsetX: Float,
  velocityX: Float,
  pageWidthPx: Float,
): Boolean {
  if (offsetX <= 0f || pageWidthPx <= 0f) return false
  // Flick back left always cancels pop.
  if (velocityX < -450f) return false
  val fraction = offsetX / pageWidthPx
  return fraction >= 0.40f || (fraction >= 0.08f && velocityX > 1100f)
}
