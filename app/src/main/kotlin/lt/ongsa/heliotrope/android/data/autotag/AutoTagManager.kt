package lt.ongsa.heliotrope.android.data.autotag

import android.content.Context
import java.io.File

/**
 * Coordinates on-device auto-tagging across Import, Detail Edit, Gallery Batch, and Settings.
 */
class AutoTagManager(
  context: Context,
  cacheRoot: File,
  taggers: List<AutoTagger> = listOf(PreviewAutoTagger()),
) {
  val preferences = AutoTagPreferences(context)
  val predictionCache = AutoTagPredictionCache(File(cacheRoot, "autotag_cache"))
  val catalog: List<AutoTagModelInfo> = DEFAULT_AUTO_TAG_MODEL_CATALOG

  private val taggersById: Map<String, AutoTagger> = taggers.associateBy { it.modelId }

  val queue = AutoTagInferenceQueue(
    predictionCache = predictionCache,
    onDiagnostics = { diag -> preferences.recordDiagnostics(diag) },
  )

  fun activeTagger(settings: AutoTagSettings = preferences.settings.value): AutoTagger? {
    val id = settings.activeModelId ?: return null
    return taggersById[id]
  }

  fun modelInfoFor(modelId: String?): AutoTagModelInfo? =
    if (modelId == null) null else catalog.firstOrNull { it.id == modelId }

  fun isModelInstalled(modelId: String): Boolean = modelId in taggersById
}
