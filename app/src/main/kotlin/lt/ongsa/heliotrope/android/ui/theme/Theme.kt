package lt.ongsa.heliotrope.android.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext

private val HeliotropeDarkColorScheme = darkColorScheme(
  primary = HeliotropePrimaryDark,
  onPrimary = HeliotropeOnPrimaryDark,
  primaryContainer = HeliotropePrimaryContainerDark,
  onPrimaryContainer = InkPrimaryDark,
  secondary = HeliotropeSecondaryDark,
  background = ObsidianBg,
  onBackground = InkPrimaryDark,
  surface = SlateSurface,
  onSurface = InkPrimaryDark,
  surfaceVariant = SlateSurfaceVariant,
  onSurfaceVariant = InkSecondaryDark,
  outline = SlateOutline,
  error = DangerRedDark,
)

private val HeliotropeLightColorScheme = lightColorScheme(
  primary = HeliotropePrimaryLight,
  onPrimary = HeliotropeOnPrimaryLight,
  primaryContainer = HeliotropePrimaryContainerLight,
  onPrimaryContainer = InkPrimaryLight,
  secondary = HeliotropeSecondaryLight,
  background = CloudBg,
  onBackground = InkPrimaryLight,
  surface = PaperSurface,
  onSurface = InkPrimaryLight,
  surfaceVariant = PaperSurfaceVariant,
  onSurfaceVariant = InkSecondaryLight,
  outline = LightOutline,
  error = DangerRedLight,
)

@Composable
fun HeliotropeTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  dynamicColor: Boolean = true,
  content: @Composable () -> Unit,
) {
  val context = LocalContext.current
  val colorScheme = when {
    dynamicColor && darkTheme -> dynamicDarkColorScheme(context)
    dynamicColor && !darkTheme -> dynamicLightColorScheme(context)
    darkTheme -> HeliotropeDarkColorScheme
    else -> HeliotropeLightColorScheme
  }

  MaterialTheme(
    colorScheme = colorScheme,
    typography = Typography,
  ) {
    // Disable Android's platform RippleDrawable / RenderNodeAnimator app-wide (prevents
    // RenderThread mFrameCallbackTask from causing AlreadyDrawn frame drops during Compose
    // transitions) and provide pure-Compose press highlight feedback for clickable elements.
    CompositionLocalProvider(
      LocalRippleConfiguration provides null,
      LocalIndication provides PressHighlightIndication,
      content = content,
    )
  }
}
