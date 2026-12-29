package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import kotlin.math.PI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val TWO_PI = (2.0 * PI).toFloat()

/**
 * SwiftUI WWDC23 `Spring(duration:bounce:)` parameterization for Compose [SpringSpec].
 *
 * - [duration]: perceptual duration (undamped period `2π / ωn`). Shorter = stiffer/faster.
 * - [bounce]: in `(-1f, 1f]`:
 *   - `0f` = critically damped (`dampingRatio = 1f`, zero overshoot)
 *   - `> 0f` = underdamped (`dampingRatio = 1f - bounce`, bouncier)
 *   - `< 0f` = overdamped (`dampingRatio = 1f / (1f + bounce)`, smoother/more damped)
 */
fun <T> perceptualSpring(
  duration: Duration = 500.milliseconds,
  bounce: Float = 0f,
  visibilityThreshold: T? = null,
): SpringSpec<T> {
  require(duration.isPositive()) { "duration must be positive, was $duration" }
  require(bounce.isFinite() && bounce > -1f && bounce <= 1f) {
    "bounce must be finite and in (-1f, 1f], was $bounce"
  }
  val periodSeconds = duration.inWholeNanoseconds / 1_000_000_000f
  val omega = TWO_PI / periodSeconds
  val dampingRatio = if (bounce >= 0f) 1f - bounce else 1f / (1f + bounce)
  return spring(
    dampingRatio = dampingRatio,
    stiffness = omega * omega,
    visibilityThreshold = visibilityThreshold,
  )
}

fun <T> smoothSpring(
  duration: Duration = 300.milliseconds,
  extraBounce: Float = 0f,
  visibilityThreshold: T? = null,
): SpringSpec<T> = perceptualSpring(
  duration = duration,
  bounce = (0.05f + extraBounce).coerceIn(-0.99f, 1f),
  visibilityThreshold = visibilityThreshold,
)

fun <T> snappySpring(
  duration: Duration = 300.milliseconds,
  extraBounce: Float = 0f,
  visibilityThreshold: T? = null,
): SpringSpec<T> = perceptualSpring(
  duration = duration,
  bounce = (0.15f + extraBounce).coerceIn(-0.99f, 1f),
  visibilityThreshold = visibilityThreshold,
)

fun <T> bouncySpring(
  duration: Duration = 350.milliseconds,
  extraBounce: Float = 0f,
  visibilityThreshold: T? = null,
): SpringSpec<T> = perceptualSpring(
  duration = duration,
  bounce = (0.30f + extraBounce).coerceIn(-0.99f, 1f),
  visibilityThreshold = visibilityThreshold,
)

fun <T> interactiveSpring(
  duration: Duration = 150.milliseconds,
  visibilityThreshold: T? = null,
): SpringSpec<T> = perceptualSpring(
  duration = duration,
  bounce = 0f,
  visibilityThreshold = visibilityThreshold,
)
