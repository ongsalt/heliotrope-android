package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.spring
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Rect

val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

fun postSharedBoundsKey(sha256: String): String = "post-bounds-$sha256"

fun thumbnailCacheKey(sha256: String): String = "heliotrope_thumb_$sha256"

/**
 * Spring physics used by `sharedBounds` for both opening zoom and velocity-preserving return.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
val PostZoomBoundsTransform: BoundsTransform = BoundsTransform { _, _ ->
  spring<Rect>(
    dampingRatio = 0.86f,
    stiffness = 380f,
  )
}

/**
 * Decides whether releasing a leftward swipe-dismiss gesture should commit pop vs spring back.
 */
fun shouldCommitLeftSwipeDismiss(
  dx: Float,
  velocityX: Float,
  dismissThresholdPx: Float,
): Boolean {
  // Explicit flick back to the right cancels dismiss even if past distance threshold.
  if (velocityX > 450f) return false
  val fraction = (-dx / dismissThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
  return dx < 0f && (fraction >= 0.22f || velocityX < -650f)
}
