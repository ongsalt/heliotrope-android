package lt.ongsa.heliotrope.android.ui.transition

import androidx.activity.BackEventCompat
import androidx.compose.animation.core.SpringSpec
import androidx.compose.ui.geometry.Rect
import kotlin.time.Duration.Companion.milliseconds

fun thumbnailCacheKey(sha256: String): String = "heliotrope_thumb_$sha256"

fun heroImageCacheKey(sha256: String): String = "heliotrope_hero_$sha256"

/**
 * Responsive spring tuned so open/close/snap-back visibly carry 2D finger fling momentum
 * into a smooth parabolic arc (similar to SwiftUI zoomTransition / iOS Photos).
 */
private val HeroRectVisibilityThreshold = Rect(0.05f, 0.05f, 0.05f, 0.05f)

val HeroOpenSpring: SpringSpec<Rect> = perceptualSpring(
  duration = 300.milliseconds,
  bounce = 0.12f,
  visibilityThreshold = HeroRectVisibilityThreshold,
)

val HeroCloseSpring: SpringSpec<Rect> = perceptualSpring(
  duration = 325.milliseconds,
  bounce = 0.14f,
  visibilityThreshold = HeroRectVisibilityThreshold,
)

val HeroSnapBackSpring: SpringSpec<Rect> = perceptualSpring(
  duration = 300.milliseconds,
  bounce = 0.12f,
  visibilityThreshold = HeroRectVisibilityThreshold,
)

/** Matching scalar springs for full-page stack slide transitions (same feel as hero springs). */
val PageSlideEnterSpring: SpringSpec<Float> = perceptualSpring(
  duration = 300.milliseconds,
  bounce = 0.12f,
  visibilityThreshold = 0.05f,
)

val PageSlidePopSpring: SpringSpec<Float> = perceptualSpring(
  duration = 325.milliseconds,
  bounce = 0.14f,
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
 * Returns `true` when [ev] represents a non-gesture Back press (3-button navbar Back, hardware
 * Back key, or Escape) rather than an interactive left/right edge swipe. Android emits these as
 * [BackEventCompat.EDGE_NONE] at `(0, 0)`, and some dispatchers emit synthetic `(0, 0)` events
 * without a real finger touch position.
 */
fun isNonEdgeBackEvent(ev: BackEventCompat): Boolean =
  ev.swipeEdge == BackEventCompat.EDGE_NONE || (ev.touchX == 0f && ev.touchY == 0f)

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
