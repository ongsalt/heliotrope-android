package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val ZeroVector1D = AnimationVector1D(0f)
internal val ZeroVector4D = AnimationVector4D(0f, 0f, 0f, 0f)

/**
 * Deterministic, frame-stepped animation backed by [TargetBasedAnimation] (inspired by `caif`).
 *
 * Unlike independent [Animatable] coroutines, multiple [SpecAnimation]s can be advanced together
 * inside a single `withFrameNanos` loop with zero Frame-0 coroutine launch lag, lockstep timing,
 * and accurate [remainingNanos] / [velocity] queries on interruption.
 */
class SpecAnimation<T, V : AnimationVector>(
  private val converter: TwoWayConverter<T, V>,
  private val zeroVelocity: V,
  initial: T,
) {
  private var animation: TargetBasedAnimation<T, V>? = null
  private var startNanos: Long? = null

  var value: T = initial
    private set

  var velocity: V = zeroVelocity
    private set

  var target: T = initial
    private set

  var playedFraction: Float = 1f
    private set

  val isRunning: Boolean
    get() = animation != null

  val remainingNanos: Long
    get() = animation?.let { ((1.0 - playedFraction) * it.durationNanos).toLong().coerceAtLeast(0L) } ?: 0L

  val velocityAsValue: T
    get() = converter.convertFromVector(velocity)

  fun animate(
    to: T,
    spec: FiniteAnimationSpec<T>,
    from: T = value,
    velocity: V = this.velocity,
    startNanos: Long? = null,
  ) {
    value = from
    target = to
    this.velocity = velocity
    this.startNanos = startNanos
    playedFraction = 0f
    animation = TargetBasedAnimation(
      animationSpec = spec,
      typeConverter = converter,
      initialValue = from,
      targetValue = to,
      initialVelocityVector = velocity,
    )
  }

  fun animateWithValueVelocity(
    to: T,
    spec: FiniteAnimationSpec<T>,
    from: T = value,
    initialVelocity: T,
    startNanos: Long? = null,
  ) {
    animate(
      to = to,
      spec = spec,
      from = from,
      velocity = converter.convertToVector(initialVelocity),
      startNanos = startNanos,
    )
  }

  fun snapTo(newValue: T) = holdAt(newValue, zeroVelocity)

  fun holdAt(newValue: T, newVelocity: V) {
    value = newValue
    velocity = newVelocity
    target = newValue
    playedFraction = 1f
    animation = null
    startNanos = null
  }

  fun advance(frameNanos: Long, durationScale: Float = 1f): Boolean {
    val active = animation ?: return false
    if (durationScale <= 0f) {
      snapTo(active.targetValue)
      return true
    }
    val start = startNanos ?: frameNanos.also { startNanos = it }
    val playTime = ((frameNanos - start) / durationScale).toLong().coerceAtLeast(0L)
    if (active.isFinishedFromNanos(playTime)) {
      snapTo(active.targetValue)
      return true
    }
    value = active.getValueFromNanos(playTime)
    velocity = active.getVelocityVectorFromNanos(playTime)
    playedFraction = if (active.durationNanos > 0L) {
      (playTime.toDouble() / active.durationNanos.toDouble()).toFloat().coerceIn(0f, 1f)
    } else {
      1f
    }
    return false
  }
}

/**
 * Unified scalar animated value supporting synchronous direct writes during gestures (`value = x`)
 * and smooth spring handoffs with velocity preservation (`prepareVelocity` + `animateTo`),
 * replacing ad-hoc `Animatable` + `liveFloat` + `activeJob` triples.
 */
class TransitionFloat(
  initialValue: Float,
) {
  private val animatable = Animatable(initialValue)
  private var snapValue by mutableFloatStateOf(initialValue)
  private var isSnapped by mutableStateOf(false)
  private var activeJob: Job? = null
  private var preparedVelocity: Float? = null
  private var generation = 0

  var value: Float
    get() = if (isSnapped) snapValue else animatable.value
    set(newValue) {
      activeJob?.cancel()
      activeJob = null
      generation++
      preparedVelocity = null
      snapValue = newValue
      isSnapped = true
    }

  val velocity: Float
    get() = if (isSnapped) 0f else animatable.velocity

  val isRunning: Boolean
    get() = activeJob?.isActive == true

  fun prepareVelocity(newVelocity: Float) {
    preparedVelocity = newVelocity
  }

  fun cancel() {
    if (activeJob != null) {
      val current = value
      activeJob?.cancel()
      activeJob = null
      generation++
      snapValue = current
      isSnapped = true
    }
  }

  fun launchAnimateTo(
    scope: CoroutineScope,
    targetValue: Float,
    animationSpec: AnimationSpec<Float> = spring(),
    initialVelocity: Float? = null,
    stopOnTargetReached: Boolean = false,
    onFinished: (() -> Unit)? = null,
  ): Job {
    activeJob?.cancel()
    val gen = ++generation
    val startSnap = if (isSnapped) snapValue else null
    val resolvedVelocity = initialVelocity ?: preparedVelocity ?: animatable.velocity
    preparedVelocity = null

    val job = scope.launch {
      var crossedTarget = false
      try {
        if (startSnap != null) {
          animatable.snapTo(startSnap)
          isSnapped = false
        }
        val startValue = animatable.value
        animatable.animateTo(
          targetValue = targetValue,
          animationSpec = animationSpec,
          initialVelocity = resolvedVelocity,
        ) {
          if (stopOnTargetReached && hasCrossedFloatTarget(value, targetValue, startValue)) {
            crossedTarget = true
            throw FloatTargetReachedCancellation
          }
        }
      } catch (ce: CancellationException) {
        if (ce !== FloatTargetReachedCancellation) throw ce
      } finally {
        if (gen == generation) {
          if (crossedTarget) {
            animatable.snapTo(targetValue)
          }
          if (activeJob === coroutineContext[Job]) {
            activeJob = null
          }
        }
      }
      if (gen == generation) {
        onFinished?.invoke()
      }
    }
    activeJob = job
    return job
  }
}

private fun hasCrossedFloatTarget(current: Float, target: Float, start: Float): Boolean =
  when {
    target > start -> current >= target
    target < start -> current <= target
    else -> true
  }

private object FloatTargetReachedCancellation : CancellationException("Crossed float target")
