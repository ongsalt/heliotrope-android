package lt.ongsa.heliotrope.android.data.autotag

import java.io.File
import kotlinx.serialization.Serializable
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

@Serializable
enum class AcceleratorBackend(val label: String) {
  NPU("NPU"),
  GPU("GPU"),
  CPU("CPU"),
  PREVIEW("Preview"),
}

enum class AutoTagMode(val key: String, val label: String) {
  SUGGEST_ONLY("suggest_only", "Suggest only"),
  AUTO_ACCEPT("auto_accept", "Auto-accept"),
  MANUAL("manual", "Manual"),
  ;

  companion object {
    fun fromKey(raw: String?): AutoTagMode =
      entries.firstOrNull { it.key == raw } ?: SUGGEST_ONLY
  }
}

data class AutoTagSettings(
  val activeModelId: String? = null,
  val mode: AutoTagMode = AutoTagMode.SUGGEST_ONLY,
  val suggestThreshold: Float = 0.35f,
  val autoAcceptThreshold: Float = 0.85f,
  val includeCharacter: Boolean = true,
  val includeCopyright: Boolean = true,
  val includeGeneral: Boolean = true,
  val includeRatingAsMeta: Boolean = false,
  val matchVaultAliases: Boolean = true,
  val batchAddTagSuggestionsEnabled: Boolean = true,
  val blockedTags: Set<String> = emptySet(),
)

data class AutoTagDiagnostics(
  val modelId: String,
  val backend: AcceleratorBackend,
  val lastInferenceTimeMs: Long,
)

@Serializable
data class RawTagPrediction(
  val rawName: String,
  val namespace: TagNamespace,
  val confidence: Float,
)

@Serializable
data class AutoTagPredictionSet(
  val modelId: String,
  val accelerator: AcceleratorBackend,
  val inferenceTimeMs: Long,
  val predictions: List<RawTagPrediction>,
)

sealed interface AutoTagJobState {
  data object Unavailable : AutoTagJobState
  data object Idle : AutoTagJobState
  data object Queued : AutoTagJobState
  data object Running : AutoTagJobState
  data class Ready(val predictionSet: AutoTagPredictionSet) : AutoTagJobState
  data class Failed(val message: String) : AutoTagJobState
}

/**
 * Single auto-tag suggestion after filtering and resolving against the user's vault tags & aliases.
 */
data class ResolvedAutoTagSuggestion(
  val rawName: String,
  val namespace: TagNamespace,
  val confidence: Float,
  val matchedTag: TagEntity? = null,
  val matchedPostCount: Int = 0,
  val matchedViaAlias: String? = null,
) {
  val effectiveNamespace: TagNamespace
    get() = matchedTag?.namespace ?: namespace

  val effectiveName: String
    get() = matchedTag?.name ?: rawName

  val displayText: String
    get() = matchedTag?.displayText ?: if (namespace == TagNamespace.GENERAL) rawName else "${namespace.key}:$rawName"

  val stableKey: String
    get() = matchedTag?.let { "id:${it.id}" } ?: "new:${effectiveNamespace.key}:$effectiveName"

  val isInVault: Boolean
    get() = matchedTag != null
}

data class BatchSharedTagSuggestion(
  val suggestion: ResolvedAutoTagSuggestion,
  val matchCount: Int,
  val analyzedCount: Int,
)

data class AutoTagModelInfo(
  val id: String,
  val displayName: String,
  val shortName: String,
  val description: String,
  val sizeLabel: String,
  val inputSizePx: Int,
  val isAvailableNow: Boolean,
)

/**
 * Pluggable on-device image tagger contract.
 * Phase 3 plugs real LiteRT / ONNX Runtime model packs (`wd-convnext-tagger-v3`, etc.) directly
 * behind this interface without touching any UI or resolver code.
 */
interface AutoTagger {
  val modelId: String
  val displayName: String
  val shortName: String
  val inputSizePx: Int
  val activeBackend: AcceleratorBackend

  suspend fun tagImage(imageFile: File): AutoTagPredictionSet

  fun close() = Unit
}

const val PREVIEW_TAGGER_MODEL_ID = "preview_heuristic_v1"

val DEFAULT_AUTO_TAG_MODEL_CATALOG: List<AutoTagModelInfo> = listOf(
  AutoTagModelInfo(
    id = PREVIEW_TAGGER_MODEL_ID,
    displayName = "Built-in Preview Tagger",
    shortName = "Preview",
    description = "Lightweight local visual-feature stub for testing the auto-tag workflow before Phase 3 ML weights.",
    sizeLabel = "0 MB · Built-in",
    inputSizePx = 224,
    isAvailableNow = true,
  ),
  AutoTagModelInfo(
    id = "wd-convnext-tagger-v3",
    displayName = "WD ConvNeXt v3",
    shortName = "WD-ConvNeXt v3",
    description = "Balanced general + character anime tagger · GPU / NPU accelerated (Phase 3 download).",
    sizeLabel = "~150 MB",
    inputSizePx = 448,
    isAvailableNow = false,
  ),
  AutoTagModelInfo(
    id = "wd-eva02-tagger-v3",
    displayName = "WD EVA02 v3",
    shortName = "WD-EVA02 v3",
    description = "High-accuracy tagger for flagship SoCs (Phase 3 download).",
    sizeLabel = "~360 MB",
    inputSizePx = 448,
    isAvailableNow = false,
  ),
)
