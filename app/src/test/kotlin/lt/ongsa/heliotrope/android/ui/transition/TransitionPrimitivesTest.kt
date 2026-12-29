package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Rect
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitionPrimitivesTest {

  @Test
  fun specAnimationAdvancesDeterministicallyAndSettles() {
    val anim = SpecAnimation(
      converter = Float.VectorConverter,
      zeroVelocity = ZeroVector1D,
      initial = 0f,
    )
    anim.animate(to = 100f, spec = tween(durationMillis = 100, easing = LinearEasing))
    assertTrue(anim.isRunning)

    // First frame establishes startNanos at 0ms -> value stays 0f.
    assertFalse(anim.advance(frameNanos = 1_000_000_000L))
    assertEquals(0f, anim.value, 1e-3f)

    // Halfway (50ms later) -> 50f.
    assertFalse(anim.advance(frameNanos = 1_050_000_000L))
    assertEquals(50f, anim.value, 1e-2f)
    assertEquals(0.5f, anim.playedFraction, 1e-2f)

    // End (100ms later) -> finishes cleanly at 100f.
    assertTrue(anim.advance(frameNanos = 1_100_000_000L))
    assertFalse(anim.isRunning)
    assertEquals(100f, anim.value, 1e-4f)
    assertEquals(0f, anim.velocity.value, 1e-4f)
  }

  @Test
  fun specAnimationWithZeroDurationScaleFinishesImmediately() {
    val anim = SpecAnimation(
      converter = Rect.VectorConverter,
      zeroVelocity = ZeroVector4D,
      initial = Rect(0f, 0f, 100f, 100f),
    )
    val target = Rect(10f, 20f, 400f, 800f)
    anim.animate(to = target, spec = HeroOpenSpring)

    assertTrue(anim.advance(frameNanos = 16_000_000L, durationScale = 0f))
    assertFalse(anim.isRunning)
    assertEquals(target, anim.value)
  }

  @Test
  fun specAnimationPreservesVelocityAcrossInterruption() {
    val anim = SpecAnimation(
      converter = Float.VectorConverter,
      zeroVelocity = ZeroVector1D,
      initial = 0f,
    )
    val springSpec = perceptualSpring<Float>(duration = 300.milliseconds, bounce = 0.1f)
    anim.animate(to = 1000f, spec = springSpec)
    anim.advance(frameNanos = 0L)
    anim.advance(frameNanos = 48_000_000L) // 48ms into spring

    val midVelocity = anim.velocity.value
    assertTrue("Expected positive velocity mid-flight, got $midVelocity", midVelocity > 100f)

    // Redirect back to 0f inheriting velocity.
    anim.animate(to = 0f, spec = springSpec, startNanos = 48_000_000L)
    assertEquals(midVelocity, anim.velocity.value, 1e-3f)
    // Next frame should still carry forward slightly due to inherited positive momentum.
    val beforeRedirect = anim.value
    anim.advance(frameNanos = 56_000_000L)
    assertTrue("Expected momentum carry on redirect", anim.value > beforeRedirect)
  }

  @Test
  fun transitionFloatDirectWriteUpdatesSynchronously() = runBlocking {
    val value = TransitionFloat(100f)
    assertEquals(100f, value.value, 1e-4f)
    value.value = 42.5f
    assertEquals(42.5f, value.value, 1e-4f)
    assertEquals(0f, value.velocity, 1e-4f)
    assertFalse(value.isRunning)
  }
}
