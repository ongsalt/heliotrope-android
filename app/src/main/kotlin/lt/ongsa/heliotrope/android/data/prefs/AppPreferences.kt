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

enum class SearchEditorStyle(val key: String, val label: String) {
  KEYBOARD_STRIP("keyboard_strip", "2-Row Strip"),
  M3_SEARCH_VIEW("m3_search_view", "M3 List"),
  ;

  companion object {
    fun fromKey(raw: String?): SearchEditorStyle =
      entries.firstOrNull { it.key == raw } ?: KEYBOARD_STRIP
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

  private val _searchEditorStyle = MutableStateFlow(
    SearchEditorStyle.fromKey(prefs.getString(KEY_SEARCH_EDITOR_STYLE, null)),
  )
  val searchEditorStyle: StateFlow<SearchEditorStyle> = _searchEditorStyle.asStateFlow()

  private val _recentSearchQueries = MutableStateFlow(loadRecentSearchQueries())
  val recentSearchQueries: StateFlow<List<String>> = _recentSearchQueries.asStateFlow()

  fun setSharePostSaveAction(action: SharePostSaveAction) {
    prefs.edit().putString(KEY_SHARE_POST_SAVE, action.key).apply()
    _sharePostSaveAction.value = action
  }

  fun setSearchEditorStyle(style: SearchEditorStyle) {
    prefs.edit().putString(KEY_SEARCH_EDITOR_STYLE, style.key).apply()
    _searchEditorStyle.value = style
  }

  fun recordRecentSearchQuery(rawQuery: String) {
    val normalized = rawQuery.trim().replace(Regex("\\s+"), " ")
    if (normalized.isEmpty()) return
    val next = buildList {
      add(normalized)
      for (existing in _recentSearchQueries.value) {
        if (existing != normalized && size < MAX_RECENT_SEARCHES) {
          add(existing)
        }
      }
    }
    prefs.edit().putString(KEY_RECENT_SEARCH_QUERIES, next.joinToString("\n")).apply()
    _recentSearchQueries.value = next
  }

  fun removeRecentSearchQuery(query: String) {
    val next = _recentSearchQueries.value.filterNot { it == query }
    prefs.edit().putString(KEY_RECENT_SEARCH_QUERIES, next.joinToString("\n")).apply()
    _recentSearchQueries.value = next
  }

  fun clearRecentSearchQueries() {
    prefs.edit().remove(KEY_RECENT_SEARCH_QUERIES).apply()
    _recentSearchQueries.value = emptyList()
  }

  private fun loadRecentSearchQueries(): List<String> =
    prefs.getString(KEY_RECENT_SEARCH_QUERIES, null)
      ?.lineSequence()
      ?.map { it.trim() }
      ?.filter { it.isNotEmpty() }
      ?.distinct()
      ?.take(MAX_RECENT_SEARCHES)
      ?.toList()
      .orEmpty()

  private companion object {
    const val KEY_SHARE_POST_SAVE = "share_post_save_action"
    const val KEY_SEARCH_EDITOR_STYLE = "search_editor_style"
    const val KEY_RECENT_SEARCH_QUERIES = "recent_search_queries"
    const val MAX_RECENT_SEARCHES = 8
  }
}
