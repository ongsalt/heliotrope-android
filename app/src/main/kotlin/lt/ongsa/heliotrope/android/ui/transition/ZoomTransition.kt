package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import kotlin.math.abs

const val ZOOM_DETAIL_OVERLAY_KEY = "heliotrope_zoom_detail_overlay"

fun zoomDetailOverlayMetadata(): Map<String, Any> = mapOf(ZOOM_DETAIL_OVERLAY_KEY to true)

enum class ZoomPhase {
  OPENING,
  SETTLED,
  DRAGGING_SWIPE,
  PREDICTIVE_BACK,
  DISMISSING,
  DISMISSED,
}

/**
 * Navigation 3 [SceneStrategy] that keeps the Gallery scene live underneath [PostDetailRoute]
 * using [OverlayScene], enabling true SwiftUI `zoomTransition` peek-through during open,
 * grab-and-swipe-left dismiss, and Android predictive back gestures.
 */
class ZoomDetailSceneStrategy<T : Any> : SceneStrategy<T> {
  override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? {
    val last = entries.lastOrNull() ?: return null
    if (last.metadata[ZOOM_DETAIL_OVERLAY_KEY] != true) return null
    val previous = entries.dropLast(1)
    if (previous.isEmpty()) return null
    return ZoomDetailOverlayScene(
      key = last.contentKey,
      previousEntries = previous,
      overlaidEntries = previous,
      detailEntry = last,
    )
  }
}

private class ZoomDetailOverlayScene<T : Any>(
  override val key: Any,
  override val previousEntries: List<NavEntry<T>>,
  override val overlaidEntries: List<NavEntry<T>>,
  private val detailEntry: NavEntry<T>,
) : OverlayScene<T> {
  override val entries: List<NavEntry<T>> = listOf(detailEntry)
  override val content: @Composable () -> Unit = {
    detailEntry.Content()
  }
}

/**
 * Tracks live screen-space rects of Gallery thumbnails and coordinates background depth/hiding
 * with the active zoomed detail overlay.
 */
@Stable
class ZoomTransitionRegistry {
  private val bounds = mutableStateMapOf<String, Rect>()

  /** Currently open/animating detail post SHA-256 (hidden in Gallery grid to avoid ghosting). */
  var activeDetailSha256 by mutableStateOf<String?>(null)

  /** Continuous 0f..1f visibility of the foreground detail overlay (drives Gallery scale/dim). */
  var detailVisibility by mutableFloatStateOf(0f)

  fun updateBounds(sha256: String, rect: Rect) {
    bounds[sha256] = rect
  }

  fun removeBounds(sha256: String) {
    bounds.remove(sha256)
  }

  fun boundsOf(sha256: String): Rect? = bounds[sha256]
}

val LocalZoomTransitionRegistry = compositionLocalOf { ZoomTransitionRegistry() }

fun thumbnailCacheKey(sha256: String): String = "heliotrope_thumb_$sha256"

/**
 * Computes the floating hero [Rect] while dragging or seeking predictive back from [anchorRect].
 */
fun computeFloatingDragRect(
  anchorRect: Rect,
  dx: Float,
  dy: Float,
  dismissThresholdPx: Float,
): Pair<Rect, Float> {
  val fraction = (abs(dx) / dismissThresholdPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
  val scale = lerp(1f, 0.70f, fraction)
  val cx = anchorRect.center.x + dx
  val cy = anchorRect.center.y + dy * 0.42f
  val halfW = (anchorRect.width * scale) / 2f
  val halfH = (anchorRect.height * scale) / 2f
  val rect = Rect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
  return rect to fraction
}

/**
 * Decides whether releasing a leftward swipe-dismiss gesture should commit dismiss vs spring back.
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
