package lt.ongsa.heliotrope.android.data.prefs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SharePostSaveAction(val key: String) {
  OPEN_IN_APP("open_in_app"),
  RETURN_TO_CALLER("return_to_caller"),
  ;

  companion object {
    fun fromKey(raw: String?): SharePostSaveAction =
      entries.firstOrNull { it.key == raw } ?: OPEN_IN_APP
  }
}

/**
 * Local device-only UI preferences (never written to the portable vault op-log).
 */
class AppPreferences(context: Context) {
  private val prefs = context.getSharedPreferences("heliotrope_app_prefs", Context.MODE_PRIVATE)

  private val _sharePostSaveAction = MutableStateFlow(
    SharePostSaveAction.fromKey(prefs.getString(KEY_SHARE_POST_SAVE, null)),
  )
  val sharePostSaveAction: StateFlow<SharePostSaveAction> = _sharePostSaveAction.asStateFlow()

  fun setSharePostSaveAction(action: SharePostSaveAction) {
    prefs.edit().putString(KEY_SHARE_POST_SAVE, action.key).apply()
    _sharePostSaveAction.value = action
  }

  private companion object {
    const val KEY_SHARE_POST_SAVE = "share_post_save_action"
  }
}
