package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.util.VelocityTracker

private const val STILL_AFTER_NANOS = 40_000_000L

/**
 * Tracks 4D per-edge velocity (`left`, `top`, `right`, `bottom` in px/s) for moving layout bounds
 * (inspired by `caif`'s `BoundsVelocityTracker`).
 *
 * Ignores brief `< 40 ms` pauses between a finger release / tap and animation takeoff so elements
 * tapped mid-scroll inherit real momentum instead of braking to zero.
 */
class BoundsVelocityTracker {
  private val topLeft = VelocityTracker()
  private val bottomRight = VelocityTracker()
  private var latest: Rect? = null
  private var latestNanos = 0L
  private var movedNanos = 0L

  val isStill: Boolean
    get() = latest != null && (latestNanos - movedNanos) >= STILL_AFTER_NANOS

  fun add(frameNanos: Long, bounds: Rect) {
    if (latest != null && frameNanos <= latestNanos) return
    latestNanos = frameNanos
    if (bounds == latest) return
    latest = bounds
    movedNanos = frameNanos

    val millis = frameNanos / 1_000_000L
    topLeft.addPosition(millis, bounds.topLeft)
    bottomRight.addPosition(millis, bounds.bottomRight)
  }

  fun reset() {
    topLeft.resetTracking()
    bottomRight.resetTracking()
    latest = null
    latestNanos = 0L
    movedNanos = 0L
  }

  fun velocityVector(nowNanos: Long = latestNanos): AnimationVector4D {
    if (latest == null || (nowNanos - movedNanos) >= STILL_AFTER_NANOS) {
      return ZeroVector4D
    }
    val start = topLeft.calculateVelocity()
    val end = bottomRight.calculateVelocity()
    return AnimationVector4D(start.x, start.y, end.x, end.y)
  }

  fun velocityRect(
    nowNanos: Long = latestNanos,
    maxSpeedPxPerSec: Float = Float.POSITIVE_INFINITY,
  ): Rect {
    val v = velocityVector(nowNanos)
    if (v == ZeroVector4D) return Rect.Zero
    return Rect(
      left = v.v1.coerceIn(-maxSpeedPxPerSec, maxSpeedPxPerSec),
      top = v.v2.coerceIn(-maxSpeedPxPerSec, maxSpeedPxPerSec),
      right = v.v3.coerceIn(-maxSpeedPxPerSec, maxSpeedPxPerSec),
      bottom = v.v4.coerceIn(-maxSpeedPxPerSec, maxSpeedPxPerSec),
    )
  }
}
