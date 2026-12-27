package lt.ongsa.heliotrope.android.data.autotag

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName

/**
 * Local device-only auto-tagging preferences (never written into portable vault op-logs).
 */
class AutoTagPreferences(context: Context) {
  private val prefs = context.getSharedPreferences("heliotrope_autotag_prefs", Context.MODE_PRIVATE)

  private val _settings = MutableStateFlow(loadSettings())
  val settings: StateFlow<AutoTagSettings> = _settings.asStateFlow()

  private val _diagnostics = MutableStateFlow<AutoTagDiagnostics?>(null)
  val diagnostics: StateFlow<AutoTagDiagnostics?> = _diagnostics.asStateFlow()

  private fun loadSettings(): AutoTagSettings {
    val activeModel = prefs.getString(KEY_ACTIVE_MODEL, null)?.takeIf { it.isNotBlank() }
    val mode = AutoTagMode.fromKey(prefs.getString(KEY_MODE, null))
    val gpuPriority = LiteRtGpuPriority.fromKey(prefs.getString(KEY_GPU_PRIORITY, null))
    val suggestThresh = prefs.getFloat(KEY_SUGGEST_THRESHOLD, 0.35f).coerceIn(0.20f, 0.95f)
    val autoAcceptThresh = prefs.getFloat(KEY_AUTO_ACCEPT_THRESHOLD, 0.85f).coerceIn(0.40f, 0.99f)
    val blocked = prefs.getStringSet(KEY_BLOCKED_TAGS, emptySet())
      .orEmpty()
      .map(::normalizeTagName)
      .filter { it.isNotEmpty() }
      .toSet()

    return AutoTagSettings(
      activeModelId = activeModel,
      mode = mode,
      useGpu = prefs.getBoolean(KEY_USE_GPU, true),
      gpuPriority = gpuPriority,
      suggestThreshold = suggestThresh,
      autoAcceptThreshold = autoAcceptThresh,
      includeArtist = prefs.getBoolean(KEY_INCLUDE_ARTIST, true),
      includeCharacter = prefs.getBoolean(KEY_INCLUDE_CHARACTER, true),
      includeCopyright = prefs.getBoolean(KEY_INCLUDE_COPYRIGHT, true),
      includeGeneral = prefs.getBoolean(KEY_INCLUDE_GENERAL, true),
      includeRatingAsMeta = prefs.getBoolean(KEY_INCLUDE_RATING_META, false),
      matchVaultAliases = prefs.getBoolean(KEY_MATCH_VAULT_ALIASES, true),
      batchAddTagSuggestionsEnabled = prefs.getBoolean(KEY_BATCH_ADD_TAG_SUGGEST, true),
      blockedTags = blocked,
    )
  }

  private fun update(transform: (AutoTagSettings) -> AutoTagSettings) {
    val next = transform(_settings.value)
    _settings.value = next
    prefs.edit()
      .putString(KEY_ACTIVE_MODEL, next.activeModelId)
      .putString(KEY_MODE, next.mode.key)
      .putBoolean(KEY_USE_GPU, next.useGpu)
      .putString(KEY_GPU_PRIORITY, next.gpuPriority.key)
      .putFloat(KEY_SUGGEST_THRESHOLD, next.suggestThreshold)
      .putFloat(KEY_AUTO_ACCEPT_THRESHOLD, next.autoAcceptThreshold)
      .putBoolean(KEY_INCLUDE_ARTIST, next.includeArtist)
      .putBoolean(KEY_INCLUDE_CHARACTER, next.includeCharacter)
      .putBoolean(KEY_INCLUDE_COPYRIGHT, next.includeCopyright)
      .putBoolean(KEY_INCLUDE_GENERAL, next.includeGeneral)
      .putBoolean(KEY_INCLUDE_RATING_META, next.includeRatingAsMeta)
      .putBoolean(KEY_MATCH_VAULT_ALIASES, next.matchVaultAliases)
      .putBoolean(KEY_BATCH_ADD_TAG_SUGGEST, next.batchAddTagSuggestionsEnabled)
      .putStringSet(KEY_BLOCKED_TAGS, next.blockedTags)
      .apply()
  }

  fun setActiveModelId(modelId: String?) = update { it.copy(activeModelId = modelId) }

  fun setMode(mode: AutoTagMode) = update { it.copy(mode = mode) }

  fun setUseGpu(enabled: Boolean) = update { it.copy(useGpu = enabled) }

  fun setGpuPriority(priority: LiteRtGpuPriority) = update { it.copy(gpuPriority = priority) }

  fun setSuggestThreshold(value: Float) = update {
    val clamped = value.coerceIn(0.20f, 0.95f)
    it.copy(
      suggestThreshold = clamped,
      autoAcceptThreshold = it.autoAcceptThreshold.coerceAtLeast(clamped),
    )
  }

  fun setAutoAcceptThreshold(value: Float) = update {
    val clamped = value.coerceIn(0.40f, 0.99f)
    it.copy(
      autoAcceptThreshold = clamped,
      suggestThreshold = it.suggestThreshold.coerceAtMost(clamped),
    )
  }

  fun setIncludeArtist(enabled: Boolean) = update { it.copy(includeArtist = enabled) }
  fun setIncludeCharacter(enabled: Boolean) = update { it.copy(includeCharacter = enabled) }
  fun setIncludeCopyright(enabled: Boolean) = update { it.copy(includeCopyright = enabled) }
  fun setIncludeGeneral(enabled: Boolean) = update { it.copy(includeGeneral = enabled) }
  fun setIncludeRatingAsMeta(enabled: Boolean) = update { it.copy(includeRatingAsMeta = enabled) }
  fun setMatchVaultAliases(enabled: Boolean) = update { it.copy(matchVaultAliases = enabled) }
  fun setBatchAddTagSuggestionsEnabled(enabled: Boolean) = update {
    it.copy(batchAddTagSuggestionsEnabled = enabled)
  }

  fun blockTag(rawName: String) {
    val norm = normalizeTagName(rawName)
    if (norm.isEmpty()) return
    update { it.copy(blockedTags = it.blockedTags + norm) }
  }

  fun unblockTag(rawName: String) {
    val norm = normalizeTagName(rawName)
    if (norm.isEmpty()) return
    update { it.copy(blockedTags = it.blockedTags - norm) }
  }

  fun recordDiagnostics(diag: AutoTagDiagnostics) {
    _diagnostics.value = diag
  }

  private companion object {
    const val KEY_ACTIVE_MODEL = "active_model_id"
    const val KEY_MODE = "mode"
    const val KEY_USE_GPU = "use_gpu"
    const val KEY_GPU_PRIORITY = "gpu_priority"
    const val KEY_SUGGEST_THRESHOLD = "suggest_threshold"
    const val KEY_AUTO_ACCEPT_THRESHOLD = "auto_accept_threshold"
    const val KEY_INCLUDE_ARTIST = "include_artist"
    const val KEY_INCLUDE_CHARACTER = "include_character"
    const val KEY_INCLUDE_COPYRIGHT = "include_copyright"
    const val KEY_INCLUDE_GENERAL = "include_general"
    const val KEY_INCLUDE_RATING_META = "include_rating_meta"
    const val KEY_MATCH_VAULT_ALIASES = "match_vault_aliases"
    const val KEY_BATCH_ADD_TAG_SUGGEST = "batch_add_tag_suggest"
    const val KEY_BLOCKED_TAGS = "blocked_tags"
  }
}
