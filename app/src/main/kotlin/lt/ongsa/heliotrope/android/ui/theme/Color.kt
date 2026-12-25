package lt.ongsa.heliotrope.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

// Dark fallback palette
val ObsidianBg = Color(0xFF0D0F14)
val SlateSurface = Color(0xFF151922)
val SlateSurfaceVariant = Color(0xFF1E2430)
val SlateOutline = Color(0xFF31394A)
val HeliotropePrimaryDark = Color(0xFFB794F6)
val HeliotropeOnPrimaryDark = Color(0xFF1B102E)
val HeliotropePrimaryContainerDark = Color(0xFF2D2346)
val HeliotropeSecondaryDark = Color(0xFF7DD3FC)
val InkPrimaryDark = Color(0xFFECEFF4)
val InkSecondaryDark = Color(0xFF9AA4B2)
val DangerRedDark = Color(0xFFF87171)

// Light fallback palette
val CloudBg = Color(0xFFF8F9FC)
val PaperSurface = Color(0xFFFFFFFF)
val PaperSurfaceVariant = Color(0xFFEEF1F6)
val LightOutline = Color(0xFFCBD5E1)
val HeliotropePrimaryLight = Color(0xFF6D28D9)
val HeliotropeOnPrimaryLight = Color(0xFFFFFFFF)
val HeliotropePrimaryContainerLight = Color(0xFFEDE9FE)
val HeliotropeSecondaryLight = Color(0xFF0369A1)
val InkPrimaryLight = Color(0xFF0F172A)
val InkSecondaryLight = Color(0xFF475569)
val DangerRedLight = Color(0xFFDC2626)

// Booru namespace colors tuned for crisp contrast in both dark and light themes
val TagMetaColor = Color(0xFFFBBF24)

private val TagArtistDark = Color(0xFFF27474)
private val TagCopyrightDark = Color(0xFFC084FC)
private val TagCharacterDark = Color(0xFF4ADE80)
private val TagGeneralDark = Color(0xFF60A5FA)
private val TagMetaDark = Color(0xFFFBBF24)

private val TagArtistLight = Color(0xFFC62828)
private val TagCopyrightLight = Color(0xFF7E22CE)
private val TagCharacterLight = Color(0xFF15803D)
private val TagGeneralLight = Color(0xFF1D4ED8)
private val TagMetaLight = Color(0xFFB45309)

@Composable
fun tagAccentColor(
  namespace: TagNamespace,
  darkTheme: Boolean = isSystemInDarkTheme(),
): Color =
  if (darkTheme) {
    when (namespace) {
      TagNamespace.ARTIST -> TagArtistDark
      TagNamespace.COPYRIGHT -> TagCopyrightDark
      TagNamespace.CHARACTER -> TagCharacterDark
      TagNamespace.GENERAL -> TagGeneralDark
      TagNamespace.META -> TagMetaDark
    }
  } else {
    when (namespace) {
      TagNamespace.ARTIST -> TagArtistLight
      TagNamespace.COPYRIGHT -> TagCopyrightLight
      TagNamespace.CHARACTER -> TagCharacterLight
      TagNamespace.GENERAL -> TagGeneralLight
      TagNamespace.META -> TagMetaLight
    }
  }

@Composable
fun tagContainerColor(
  namespace: TagNamespace,
  darkTheme: Boolean = isSystemInDarkTheme(),
): Color =
  tagAccentColor(namespace, darkTheme).copy(alpha = if (darkTheme) 0.16f else 0.11f)
