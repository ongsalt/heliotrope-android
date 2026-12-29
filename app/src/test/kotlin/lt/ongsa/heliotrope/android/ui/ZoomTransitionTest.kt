package lt.ongsa.heliotrope.android.ui

import androidx.activity.BackEventCompat
import lt.ongsa.heliotrope.android.ui.transition.isNonEdgeBackEvent
import lt.ongsa.heliotrope.android.ui.transition.shouldCommitHeroPullDownDismiss
import lt.ongsa.heliotrope.android.ui.transition.shouldCommitPageSlideDismiss
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTransitionTest {
  @Test
  fun heroPullDownDismissCommitsOnlyOnDownwardPullOrFlick() {
    // Downward past 32% of dismissThresholdPx (~70dp on 220dp threshold) commits.
    assertTrue(shouldCommitHeroPullDownDismiss(dy = 70f, velocityY = 0f, dismissThresholdPx = 200f))
    // Downward deliberate flick past 10% commits.
    assertTrue(shouldCommitHeroPullDownDismiss(dy = 25f, velocityY = 1050f, dismissThresholdPx = 200f))
    // Short slow drag cancels.
    assertFalse(shouldCommitHeroPullDownDismiss(dy = 45f, velocityY = 0f, dismissThresholdPx = 200f))
    // Tiny jitter flick under 10% cancels.
    assertFalse(shouldCommitHeroPullDownDismiss(dy = 10f, velocityY = 1200f, dismissThresholdPx = 200f))
    // Upward drag does not trigger pull-down dismiss.
    assertFalse(shouldCommitHeroPullDownDismiss(dy = -120f, velocityY = -1500f, dismissThresholdPx = 200f))
    // Flick back upward cancels even past distance threshold.
    assertFalse(shouldCommitHeroPullDownDismiss(dy = 120f, velocityY = -600f, dismissThresholdPx = 200f))
  }

  @Test
  fun pageSlideDismissCommitsOnlyOnRightwardFortyPercentOrFlick() {
    // Small drag + stop cancels (10% and 35% of 1000px page).
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 100f, velocityX = 0f, pageWidthPx = 1000f))
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 350f, velocityX = 0f, pageWidthPx = 1000f))
    // Rightward drag past 40% commits.
    assertTrue(shouldCommitPageSlideDismiss(offsetX = 420f, velocityX = 0f, pageWidthPx = 1000f))
    // Leftward drag does not commit in-page slide.
    assertFalse(shouldCommitPageSlideDismiss(offsetX = -500f, velocityX = -1500f, pageWidthPx = 1000f))
    // Deliberate rightward flick past 8% commits; tiny jitter flick under 8% cancels.
    assertTrue(shouldCommitPageSlideDismiss(offsetX = 100f, velocityX = 1400f, pageWidthPx = 1000f))
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 40f, velocityX = 1400f, pageWidthPx = 1000f))
    // Flick back left cancels even past 40%.
    assertFalse(shouldCommitPageSlideDismiss(offsetX = 500f, velocityX = -600f, pageWidthPx = 1000f))
  }

  @Test
  fun nonEdgeBackEventDetectsEdgeNoneAndZeroOriginPresses() {
    assertTrue(
      isNonEdgeBackEvent(
        BackEventCompat(touchX = 0f, touchY = 0f, progress = 0f, swipeEdge = BackEventCompat.EDGE_NONE),
      ),
    )
    assertTrue(
      isNonEdgeBackEvent(
        BackEventCompat(touchX = 0f, touchY = 0f, progress = 0.5f, swipeEdge = BackEventCompat.EDGE_NONE),
      ),
    )
    assertTrue(
      isNonEdgeBackEvent(
        BackEventCompat(touchX = 0f, touchY = 0f, progress = 0f, swipeEdge = BackEventCompat.EDGE_LEFT),
      ),
    )
    assertFalse(
      isNonEdgeBackEvent(
        BackEventCompat(touchX = 12f, touchY = 540f, progress = 0.1f, swipeEdge = BackEventCompat.EDGE_LEFT),
      ),
    )
    assertFalse(
      isNonEdgeBackEvent(
        BackEventCompat(touchX = 1068f, touchY = 620f, progress = 0.25f, swipeEdge = BackEventCompat.EDGE_RIGHT),
      ),
    )
  }
}
