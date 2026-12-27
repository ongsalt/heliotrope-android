package lt.ongsa.heliotrope.android.data.autotag

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace

@Serializable
enum class AcceleratorBackend(val label: String) {
  NPU("NPU"),
  VULKAN("Vulkan"),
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

enum class LiteRtGpuPriority(val key: String, val label: String) {
  LOW("low", "Low"),
  DEFAULT("default", "Default"),
  NORMAL("normal", "Normal"),
  HIGH("high", "High"),
  ;

  companion object {
    fun fromKey(raw: String?): LiteRtGpuPriority =
      entries.firstOrNull { it.key == raw } ?: LOW
  }
}

data class AutoTagSettings(
  val activeModelId: String? = null,
  val mode: AutoTagMode = AutoTagMode.SUGGEST_ONLY,
  val useGpu: Boolean = true,
  val gpuPriority: LiteRtGpuPriority = LiteRtGpuPriority.LOW,
  val suggestThreshold: Float = 0.35f,
  val autoAcceptThreshold: Float = 0.85f,
  val includeArtist: Boolean = true,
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
private val EmptyRuntimeStatusFlow: StateFlow<String?> = MutableStateFlow(null)

interface AutoTagger {
  val modelId: String
  val displayName: String
  val shortName: String
  val inputSizePx: Int
  val activeBackend: AcceleratorBackend
  val runtimeStatus: StateFlow<String?>
    get() = EmptyRuntimeStatusFlow

  suspend fun tagImage(imageFile: File): AutoTagPredictionSet

  fun close() = Unit
}

const val PREVIEW_TAGGER_MODEL_ID = "preview_heuristic_v1"
const val VULKAN_HARUKA_MODEL_ID = "haruka-compressed-vulkan"

val DEFAULT_AUTO_TAG_MODEL_CATALOG: List<AutoTagModelInfo> = listOf(
  AutoTagModelInfo(
    id = VULKAN_HARUKA_MODEL_ID,
    displayName = "Haruka Tagger (Vulkan)",
    shortName = "Haruka VK",
    description = "Vulkan 1.3 · 98.8k Danbooru tags (alpindale/haruka-compressed)",
    sizeLabel = "Not installed · ~187 MB",
    inputSizePx = 448,
    isAvailableNow = false,
  ),
  AutoTagModelInfo(
    id = "haruka-tagger-fp16",
    displayName = "Haruka Tagger (FP16)",
    shortName = "Haruka FP16",
    description = "LiteRT · FP16 weights · 98.8k Danbooru tags",
    sizeLabel = "Not installed · ~390 MB",
    inputSizePx = 448,
    isAvailableNow = false,
  ),
  AutoTagModelInfo(
    id = PREVIEW_TAGGER_MODEL_ID,
    displayName = "Preview Tagger (Debug)",
    shortName = "Preview",
    description = "Local heuristic stub for testing auto-tag UI without a model",
    sizeLabel = "Built-in · Debug only",
    inputSizePx = 224,
    isAvailableNow = true,
  ),
)
