package lt.ongsa.heliotrope.android.ui.theme

import androidx.compose.ui.graphics.Color
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

val ObsidianBg = Color(0xFF0D0F14)
val SlateSurface = Color(0xFF151922)
val SlateSurfaceVariant = Color(0xFF1E2430)
val SlateOutline = Color(0xFF31394A)
val HeliotropePrimary = Color(0xFFB794F6)
val HeliotropeOnPrimary = Color(0xFF1B102E)
val HeliotropeSecondary = Color(0xFF7DD3FC)
val InkPrimary = Color(0xFFECEFF4)
val InkSecondary = Color(0xFF9AA4B2)
val DangerRed = Color(0xFFF87171)

// Booru namespace colors (Danbooru-inspired, tuned for crisp legibility on dark surfaces)
val TagArtistColor = Color(0xFFF27474)
val TagCopyrightColor = Color(0xFFC084FC)
val TagCharacterColor = Color(0xFF4ADE80)
val TagGeneralColor = Color(0xFF60A5FA)
val TagMetaColor = Color(0xFFFBBF24)

fun tagAccentColor(namespace: TagNamespace): Color =
  when (namespace) {
    TagNamespace.ARTIST -> TagArtistColor
    TagNamespace.COPYRIGHT -> TagCopyrightColor
    TagNamespace.CHARACTER -> TagCharacterColor
    TagNamespace.GENERAL -> TagGeneralColor
    TagNamespace.META -> TagMetaColor
  }

fun tagContainerColor(namespace: TagNamespace): Color =
  tagAccentColor(namespace).copy(alpha = 0.16f)
