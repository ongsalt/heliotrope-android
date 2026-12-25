package lt.ongsa.heliotrope.android.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import java.io.File
import lt.ongsa.heliotrope.android.ui.transition.LocalHeroTransitionController

@Composable
fun PostDetailHeroImage(
  sha256: String,
  imageRequest: ImageRequest?,
  aspectRatio: Float,
  modifier: Modifier = Modifier,
) {
  val heroController = LocalHeroTransitionController.current

  Box(
    modifier = modifier
      .fillMaxWidth()
      .aspectRatio(aspectRatio)
      .onGloballyPositioned { coords ->
        heroController?.registerDetailHeroBounds(sha256, coords)
      }
      .graphicsLayer {
        alpha = if (heroController?.shouldHideDetailHero(sha256) == true) 0f else 1f
      },
    contentAlignment = Alignment.Center,
  ) {
    if (imageRequest != null) {
      AsyncImage(
        model = imageRequest,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    }
  }
}

@Composable
fun FullscreenZoomableImage(
  file: File,
  onExit: () -> Unit,
) {
  var scale by remember { mutableFloatStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }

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
    AsyncImage(
      model = file,
      contentDescription = null,
      contentScale = ContentScale.Fit,
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer(
          scaleX = scale,
          scaleY = scale,
          translationX = offset.x,
          translationY = offset.y,
        ),
    )

    IconButton(
      onClick = onExit,
      modifier = Modifier
        .align(Alignment.TopEnd)
        .padding(top = 40.dp, end = 12.dp)
        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(999.dp)),
    ) {
      Icon(Icons.Default.FullscreenExit, contentDescription = "Exit fullscreen", tint = Color.White)
    }
  }
}
