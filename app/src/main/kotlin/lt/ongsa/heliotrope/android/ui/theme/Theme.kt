package lt.ongsa.heliotrope.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val ColorContainerPrimary = androidx.compose.ui.graphics.Color(0xFF2D2346)

private val HeliotropeDarkColorScheme = darkColorScheme(
  primary = HeliotropePrimary,
  onPrimary = HeliotropeOnPrimary,
  primaryContainer = ColorContainerPrimary,
  onPrimaryContainer = InkPrimary,
  secondary = HeliotropeSecondary,
  background = ObsidianBg,
  onBackground = InkPrimary,
  surface = SlateSurface,
  onSurface = InkPrimary,
  surfaceVariant = SlateSurfaceVariant,
  onSurfaceVariant = InkSecondary,
  outline = SlateOutline,
  error = DangerRed,
)

@Composable
fun HeliotropeTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = HeliotropeDarkColorScheme,
    typography = Typography,
    content = content,
  )
}
