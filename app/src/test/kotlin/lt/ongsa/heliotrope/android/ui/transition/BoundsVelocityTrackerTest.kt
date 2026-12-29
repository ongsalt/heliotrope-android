package lt.ongsa.heliotrope.android.ui.transition

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundsVelocityTrackerTest {

  @Test
  fun tracksPerEdgeVelocityDuringScroll() {
    val tracker = BoundsVelocityTracker()
    // Simulate upward scroll at -1000 px/s across 5 frames (10ms steps).
    for (i in 0..5) {
      val tNanos = i * 10_000_000L
      val y = 500f - i * 10f
      tracker.add(tNanos, Rect(0f, y, 200f, y + 200f))
    }
    assertFalse(tracker.isStill)
    val vel = tracker.velocityRect(nowNanos = 50_000_000L)
    assertEquals(0f, vel.left, 1f)
    assertEquals(0f, vel.right, 1f)
    assertTrue("Expected upward top velocity ~-1000, got ${vel.top}", vel.top < -800f)
    assertTrue("Expected upward bottom velocity ~-1000, got ${vel.bottom}", vel.bottom < -800f)
  }

  @Test
  fun ignoresBriefPauseBeforeTakeoffButZeroesAfter40Ms() {
    val tracker = BoundsVelocityTracker()
    for (i in 0..4) {
      val tNanos = i * 10_000_000L
      val y = 400f + i * 15f
      tracker.add(tNanos, Rect(0f, y, 100f, y + 100f))
    }
    // 16ms later (single frame pause) -> still keeps momentum.
    tracker.add(56_000_000L, Rect(0f, 460f, 100f, 560f))
    assertFalse(tracker.isStill)
    assertTrue(tracker.velocityRect(nowNanos = 56_000_000L).top > 500f)

    // 50ms after last movement -> considered still.
    assertEquals(Rect.Zero, tracker.velocityRect(nowNanos = 95_000_000L))
  }
}
