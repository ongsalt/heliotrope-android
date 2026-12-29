package lt.ongsa.heliotrope.android.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SingleChoiceSegmentedButtonRowScope
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import lt.ongsa.heliotrope.android.ui.transition.perceptualSpring

private const val MAX_HIGHLIGHT_ALPHA = 0.10f
private val HighlightFadeOutSpec = tween<Float>(durationMillis = 120, easing = FastOutSlowInEasing)
private val PressScaleDownSpec = tween<Float>(durationMillis = 65, easing = FastOutSlowInEasing)
private val PressScaleReleaseSpec = perceptualSpring<Float>(duration = 210.milliseconds, bounce = 0.28f)

/**
 * Pure-Compose press highlight indication replacing Android's platform `RippleDrawable`.
 *
 * Runs strictly in Compose's UI/draw loop (zero `RenderNodeAnimator`, zero `RenderThread`
 * `mFrameCallbackTask` races, zero recompositions): snaps immediately on press-down and fades out
 * smoothly over 120 ms on release/cancel, using `LocalContentColor` at 10% max alpha.
 */
data object PressHighlightIndication : IndicationNodeFactory {
  override fun create(interactionSource: InteractionSource): DelegatableNode =
    PressHighlightNode(interactionSource)
}

private class PressHighlightNode(
  private var interactionSource: InteractionSource,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

  private val pressAlpha = Animatable(0f)
  private var collectJob: Job? = null
  private var animJob: Job? = null
  private var pressedCount = 0

  override fun onAttach() {
    startCollecting()
  }

  override fun onDetach() {
    collectJob?.cancel()
    collectJob = null
    animJob?.cancel()
    animJob = null
    pressedCount = 0
  }

  private fun startCollecting() {
    collectJob?.cancel()
    pressedCount = 0
    collectJob = coroutineScope.launch {
      interactionSource.interactions.collect { interaction ->
        when (interaction) {
          is PressInteraction.Press -> {
            pressedCount++
            if (pressedCount == 1) {
              animJob?.cancel()
              animJob = launch { pressAlpha.snapTo(1f) }
            }
          }
          is PressInteraction.Release, is PressInteraction.Cancel -> {
            pressedCount = (pressedCount - 1).coerceAtLeast(0)
            if (pressedCount == 0) {
              animJob?.cancel()
              animJob = launch { pressAlpha.animateTo(0f, HighlightFadeOutSpec) }
            }
          }
        }
      }
    }
  }

  override fun ContentDrawScope.draw() {
    drawContent()
    val progress = pressAlpha.value
    if (progress > 0.001f) {
      val tint = currentValueOf(LocalContentColor).takeOrElse { Color.Gray }
      drawRect(color = tint.copy(alpha = MAX_HIGHLIGHT_ALPHA * progress))
    }
  }
}

/**
 * Lightweight pure-Compose tactile press feedback (subtle scale + alpha dim in graphics-layer phase,
 * zero recompositions, zero relayouts, zero platform `RippleDrawable` / `RenderNodeAnimator`).
 *
 * Pair with Material 3 buttons (`IconButton`, `Button`, `TextButton`, `FloatingActionButton`) via a
 * shared `interactionSource` when `LocalRippleConfiguration` is `null`.
 */
fun Modifier.pressScaleFeedback(
  interactionSource: InteractionSource,
  pressedScale: Float = 0.94f,
  pressedAlpha: Float = 0.78f,
): Modifier = this then PressScaleFeedbackElement(
  interactionSource = interactionSource,
  pressedScale = pressedScale,
  pressedAlpha = pressedAlpha,
)

private data class PressScaleFeedbackElement(
  val interactionSource: InteractionSource,
  val pressedScale: Float,
  val pressedAlpha: Float,
) : ModifierNodeElement<PressScaleFeedbackNode>() {

  override fun create(): PressScaleFeedbackNode = PressScaleFeedbackNode(
    interactionSource = interactionSource,
    pressedScale = pressedScale,
    pressedAlpha = pressedAlpha,
  )

  override fun update(node: PressScaleFeedbackNode) {
    node.update(
      interactionSource = interactionSource,
      pressedScale = pressedScale,
      pressedAlpha = pressedAlpha,
    )
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "pressScaleFeedback"
    properties["pressedScale"] = pressedScale
    properties["pressedAlpha"] = pressedAlpha
  }
}

private class PressScaleFeedbackNode(
  private var interactionSource: InteractionSource,
  private var pressedScale: Float,
  private var pressedAlpha: Float,
) : Modifier.Node(), LayoutModifierNode {

  private val pressProgress = Animatable(0f)
  private var collectJob: Job? = null
  private var animJob: Job? = null
  private var pressedCount = 0

  override fun onAttach() {
    startCollecting()
  }

  override fun onDetach() {
    collectJob?.cancel()
    collectJob = null
    animJob?.cancel()
    animJob = null
    pressedCount = 0
  }

  fun update(
    interactionSource: InteractionSource,
    pressedScale: Float,
    pressedAlpha: Float,
  ) {
    val sourceChanged = this.interactionSource !== interactionSource
    this.interactionSource = interactionSource
    this.pressedScale = pressedScale
    this.pressedAlpha = pressedAlpha
    if (sourceChanged && isAttached) {
      startCollecting()
    }
  }

  private fun startCollecting() {
    collectJob?.cancel()
    pressedCount = 0
    collectJob = coroutineScope.launch {
      interactionSource.interactions.collect { interaction ->
        when (interaction) {
          is PressInteraction.Press -> {
            pressedCount++
            if (pressedCount == 1) {
              animJob?.cancel()
              animJob = launch { pressProgress.animateTo(1f, PressScaleDownSpec) }
            }
          }
          is PressInteraction.Release, is PressInteraction.Cancel -> {
            pressedCount = (pressedCount - 1).coerceAtLeast(0)
            if (pressedCount == 0) {
              animJob?.cancel()
              animJob = launch { pressProgress.animateTo(0f, PressScaleReleaseSpec) }
            }
          }
        }
      }
    }
  }

  override fun MeasureScope.measure(
    measurable: Measurable,
    constraints: Constraints,
  ): MeasureResult {
    val placeable = measurable.measure(constraints)
    return layout(placeable.width, placeable.height) {
      placeable.placeWithLayer(0, 0) {
        val p = pressProgress.value
        if (p > 0.0005f) {
          if (pressedScale != 1f) {
            val s = lerp(1f, pressedScale, p)
            scaleX = s
            scaleY = s
          }
          if (pressedAlpha < 1f) {
            alpha = lerp(1f, pressedAlpha, p)
          }
        }
      }
    }
  }
}

/** Drop-in `IconButton` with pure-Compose scale/alpha press feedback (zero `RippleDrawable`). */
@Composable
fun TactileIconButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  content: @Composable () -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  IconButton(
    onClick = onClick,
    modifier = modifier.pressScaleFeedback(interactionSource),
    enabled = enabled,
    interactionSource = interactionSource,
    content = content,
  )
}

/** Drop-in `TextButton` with pure-Compose scale/alpha press feedback (zero `RippleDrawable`). */
@Composable
fun TactileTextButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  content: @Composable RowScope.() -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  TextButton(
    onClick = onClick,
    modifier = modifier.pressScaleFeedback(interactionSource),
    enabled = enabled,
    interactionSource = interactionSource,
    content = content,
  )
}

/**
 * Drop-in filled `Button` with pure-Compose scale press feedback (zero `RippleDrawable`).
 * Keeps `pressedAlpha = 1f` so elevated button shadows are never clipped by an offscreen layer.
 */
@Composable
fun TactileButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  content: @Composable RowScope.() -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  Button(
    onClick = onClick,
    modifier = modifier.pressScaleFeedback(
      interactionSource = interactionSource,
      pressedScale = 0.96f,
      pressedAlpha = 1f,
    ),
    enabled = enabled,
    interactionSource = interactionSource,
    content = content,
  )
}

/** Drop-in `OutlinedButton` with pure-Compose scale/alpha press feedback (zero `RippleDrawable`). */
@Composable
fun TactileOutlinedButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  content: @Composable RowScope.() -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  OutlinedButton(
    onClick = onClick,
    modifier = modifier.pressScaleFeedback(
      interactionSource = interactionSource,
      pressedScale = 0.96f,
      pressedAlpha = 0.84f,
    ),
    enabled = enabled,
    interactionSource = interactionSource,
    content = content,
  )
}

/** Drop-in `FilterChip` with pure-Compose scale/alpha press feedback (zero `RippleDrawable`). */
@Composable
fun TactileFilterChip(
  selected: Boolean,
  onClick: () -> Unit,
  label: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
) {
  val interactionSource = remember { MutableInteractionSource() }
  FilterChip(
    selected = selected,
    onClick = onClick,
    label = label,
    modifier = modifier.pressScaleFeedback(
      interactionSource = interactionSource,
      pressedScale = 0.95f,
      pressedAlpha = 0.86f,
    ),
    enabled = enabled,
    interactionSource = interactionSource,
  )
}

/**
 * Drop-in `SegmentedButton` with pure-Compose press dim feedback (zero `RippleDrawable`).
 * Keeps `pressedScale = 1f` so joined segment borders remain aligned.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SingleChoiceSegmentedButtonRowScope.TactileSegmentedButton(
  selected: Boolean,
  onClick: () -> Unit,
  shape: Shape,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  label: @Composable () -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  SegmentedButton(
    selected = selected,
    onClick = onClick,
    shape = shape,
    modifier = modifier.pressScaleFeedback(
      interactionSource = interactionSource,
      pressedScale = 1f,
      pressedAlpha = 0.76f,
    ),
    enabled = enabled,
    interactionSource = interactionSource,
    label = label,
  )
}
