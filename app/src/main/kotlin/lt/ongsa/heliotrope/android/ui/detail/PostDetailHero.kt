package lt.ongsa.heliotrope.android.ui.detail

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import lt.ongsa.heliotrope.android.ui.components.FULLSCREEN_MAX_DIMENSION_PX
import lt.ongsa.heliotrope.android.ui.components.LocalFileImage
import lt.ongsa.heliotrope.android.ui.components.LocalHeroImage
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.transition.LocalDetailVisitController
import lt.ongsa.heliotrope.android.ui.transition.captureHeroLayer
import lt.ongsa.heliotrope.android.ui.transition.heroImageCacheKey
import lt.ongsa.heliotrope.android.ui.transition.thumbnailCacheKey

@Composable
fun PostDetailHeroImage(
  sha256: String,
  mediaFile: File?,
  aspectRatio: Float,
  modifier: Modifier = Modifier,
  loadFullHero: Boolean = true,
) {
  val visitController = LocalDetailVisitController.current

  Box(
    modifier = modifier
      .fillMaxWidth()
      .aspectRatio(aspectRatio)
      .onGloballyPositioned { coords ->
        visitController?.registerDetailHeroBounds(sha256, coords)
      }
      .graphicsLayer {
        alpha = if (visitController?.shouldHideDetailHero(sha256) == true) 0f else 1f
      },
    contentAlignment = Alignment.Center,
  ) {
    if (mediaFile != null) {
      LocalHeroImage(
        sha256 = sha256,
        mediaFile = mediaFile,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        loadFullHero = loadFullHero,
        modifier = Modifier
          .fillMaxSize()
          .captureHeroLayer { snapshot ->
            visitController?.registerDetailHeroLayer(sha256, snapshot)
          },
      )
    }
  }
}

@Composable
fun FullscreenZoomableImage(
  file: File,
  onExit: () -> Unit,
  sha256: String? = null,
) {
  val view = LocalView.current
  DisposableEffect(view) {
    val window = view.context.findActivity()?.window
    val controller = window?.let { WindowCompat.getInsetsController(it, view) }
    val previousBehavior = controller?.systemBarsBehavior
    controller?.systemBarsBehavior =
      WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controller?.hide(WindowInsetsCompat.Type.systemBars())
    onDispose {
      controller?.show(WindowInsetsCompat.Type.systemBars())
      if (previousBehavior != null) {
        controller.systemBarsBehavior = previousBehavior
      }
    }
  }

  var scale by remember { mutableFloatStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }
  var showControls by remember { mutableStateOf(false) }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black)
      .pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ ->
          val newScale = (scale * zoom).coerceIn(1f, 5f)
          scale = newScale
          offset = if (newScale > 1f) offset + pan else Offset.Zero
        }
      }
      .pointerInput(Unit) {
        detectTapGestures(
          onTap = { showControls = !showControls },
          onDoubleTap = {
            if (scale > 1.05f) {
              scale = 1f
              offset = Offset.Zero
            } else {
              scale = 2.5f
            }
          },
        )
      },
  ) {
    LocalFileImage(
      file = file,
      maxDimensionPx = FULLSCREEN_MAX_DIMENSION_PX,
      contentDescription = null,
      contentScale = ContentScale.Fit,
      placeholderKeys = sha256?.let { listOf(heroImageCacheKey(it), thumbnailCacheKey(it)) }.orEmpty(),
      thumbnailFallbackSha = sha256,
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer(
          scaleX = scale,
          scaleY = scale,
          translationX = offset.x,
          translationY = offset.y,
        ),
    )

    AnimatedVisibility(
      visible = showControls,
      enter = fadeIn(),
      exit = fadeOut(),
      modifier = Modifier
        .align(Alignment.TopEnd)
        .displayCutoutPadding()
        .padding(12.dp),
    ) {
      TactileIconButton(
        onClick = onExit,
        modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(999.dp)),
      ) {
        Icon(Icons.Default.Close, contentDescription = "Exit fullscreen", tint = Color.White)
      }
    }
  }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}
