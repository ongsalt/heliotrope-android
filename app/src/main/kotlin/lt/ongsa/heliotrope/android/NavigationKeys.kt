package lt.ongsa.heliotrope.android

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object GalleryRoute : NavKey

@Serializable
data class PostDetailRoute(
  val sha256: String,
  val extension: String = "",
  val width: Int = 0,
  val height: Int = 0,
) : NavKey

@Serializable data class ImportRoute(val sessionId: Long = 0L) : NavKey

@Serializable data object TagsRoute : NavKey

@Serializable data object VaultSettingsRoute : NavKey
