package lt.ongsa.heliotrope.android.ui.importer

import java.io.File
import lt.ongsa.heliotrope.android.data.autotag.AutoTagJobState
import lt.ongsa.heliotrope.android.data.autotag.ResolvedAutoTagSuggestion
import lt.ongsa.heliotrope.android.data.remote.RemoteImageCandidate
import lt.ongsa.heliotrope.android.data.remote.SourceExtractionResult
import lt.ongsa.heliotrope.android.data.repository.BatchImportRequest
import lt.ongsa.heliotrope.android.data.repository.BatchImportTagDraft
import lt.ongsa.heliotrope.android.data.repository.ImportDuplicateAction
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl

enum class ImportEditScope {
  /** Single-image session: edits mutate the single image directly (no scope tabs shown). */
  SINGLE,
  /** Multi-image session inspecting/editing the currently active image. */
  PER_IMAGE,
  /** Multi-image session editing shared metadata applied across all selected images. */
  ALL_SELECTED,
}

sealed interface TagProvenance {
  data object Manual : TagProvenance
  data class SourceExtractor(val extractorId: String) : TagProvenance
  data class AutoTagger(val modelId: String, val confidence: Float) : TagProvenance
}

/**
 * In-memory draft tag used during import staging. Zero `TAG_UPSERT` op-log writes happen until
 * the user explicitly taps Save.
 */
sealed interface DraftTag : Comparable<DraftTag> {
  val namespace: TagNamespace
  val name: String
  val displayText: String
  val provenance: TagProvenance
  val stableKey: String

  fun toBatchImportTagDraft(): BatchImportTagDraft

  override fun compareTo(other: DraftTag): Int {
    val nsCmp = namespace.sortOrder.compareTo(other.namespace.sortOrder)
    if (nsCmp != 0) return nsCmp
    val nameCmp = name.compareTo(other.name)
    return if (nameCmp != 0) nameCmp else stableKey.compareTo(other.stableKey)
  }

  data class Existing(
    val entity: TagEntity,
    override val provenance: TagProvenance = TagProvenance.Manual,
  ) : DraftTag {
    override val namespace: TagNamespace get() = entity.namespace
    override val name: String get() = entity.name
    override val displayText: String get() = entity.displayText
    override val stableKey: String get() = "id:${entity.id}"
    override fun toBatchImportTagDraft(): BatchImportTagDraft = BatchImportTagDraft.Existing(entity)
  }

  data class Pending(
    val input: ParsedTagInput,
    override val provenance: TagProvenance = TagProvenance.Manual,
  ) : DraftTag {
    override val namespace: TagNamespace get() = input.effectiveNamespace
    override val name: String get() = input.name
    override val displayText: String get() = input.displayText
    override val stableKey: String get() = "new:${namespace.key}:$name"
    override fun toBatchImportTagDraft(): BatchImportTagDraft = BatchImportTagDraft.Pending(input)
  }
}

data class DuplicateMatch(
  val existingSha256: String,
  val existingDetail: PostDetail,
  val isExactSha: Boolean,
  /** Non-null for perceptual hash near-duplicates (Phase 4). */
  val hammingDistance: Int? = null,
)

sealed interface StagedMediaState {
  data class Downloading(
    val candidate: RemoteImageCandidate,
    val backendName: String,
    val extractorId: String,
    val importMethod: String,
  ) : StagedMediaState

  data class Ready(
    val localFile: File,
    val sha256: String,
    val mimeType: String,
    val ext: String,
    val width: Int,
    val height: Int,
    val fileSize: Long,
    val originalFilename: String?,
  ) : StagedMediaState

  data class Failed(
    val candidate: RemoteImageCandidate,
    val backendName: String,
    val extractorId: String,
    val importMethod: String,
    val error: String,
  ) : StagedMediaState
}

data class StagedItemState(
  val id: String,
  val media: StagedMediaState,
  val originLabel: String? = null,
  val altText: String? = null,
  val importMethod: String? = null,
  val selected: Boolean = true,
  val duplicate: DuplicateMatch? = null,
  val duplicateAction: ImportDuplicateAction = ImportDuplicateAction.IMPORT_NEW,
  val localTags: List<DraftTag> = emptyList(),
  val excludedSharedTagKeys: Set<String> = emptySet(),
  val localSources: List<String> = emptyList(),
  val excludedSharedSources: Set<String> = emptySet(),
  val localNoteOverride: String? = null,
  val autoTagState: AutoTagJobState = AutoTagJobState.Idle,
  val autoTagThresholdOverride: Float? = null,
  val autoTagVaultOnly: Boolean = false,
  val dismissedSuggestionKeys: Set<String> = emptySet(),
  val autoAcceptAppliedForModelId: String? = null,
) {
  val readyMedia: StagedMediaState.Ready?
    get() = media as? StagedMediaState.Ready

  val isExactDuplicate: Boolean
    get() = duplicate?.isExactSha == true
}

data class SharedBatchMetadata(
  val tags: List<DraftTag> = emptyList(),
  val sources: List<String> = emptyList(),
  val note: String = "",
)

data class SavePlanSummary(
  val newCount: Int,
  val mergeCount: Int,
  val downloadingSelectedCount: Int,
) {
  val actionableCount: Int get() = newCount + mergeCount
}

data class ImportSessionState(
  val items: List<StagedItemState> = emptyList(),
  val shared: SharedBatchMetadata = SharedBatchMetadata(),
  val activeItemIndex: Int = 0,
  val batchScope: ImportEditScope = ImportEditScope.PER_IMAGE,
) {
  val effectiveScope: ImportEditScope
    get() = if (items.size <= 1) ImportEditScope.SINGLE else batchScope

  val clampedActiveIndex: Int
    get() = if (items.isEmpty()) 0 else activeItemIndex.coerceIn(0, items.lastIndex)

  val activeItem: StagedItemState?
    get() = items.getOrNull(clampedActiveIndex)

  val selectedCount: Int
    get() = items.count { it.selected }

  val hasUnsavedWork: Boolean
    get() = items.isNotEmpty() ||
      shared.tags.isNotEmpty() ||
      shared.sources.isNotEmpty() ||
      shared.note.isNotBlank()
}

/**
 * Effective tag list saved for [item] when layered on top of [shared].
 */
fun effectiveTagsFor(item: StagedItemState, shared: SharedBatchMetadata): List<DraftTag> {
  val inherited = shared.tags.filterNot { it.stableKey in item.excludedSharedTagKeys }
  return (inherited + item.localTags).distinctBy { it.stableKey }.sorted()
}

/**
 * Effective source URLs saved for [item] when layered on top of [shared].
 */
fun effectiveSourcesFor(item: StagedItemState, shared: SharedBatchMetadata): List<String> {
  val inherited = shared.sources.filterNot { it in item.excludedSharedSources }
  return (inherited + item.localSources).distinct()
}

/**
 * Effective note saved for [item] (`localNoteOverride` wins if non-null, otherwise `shared.note`).
 */
fun effectiveNoteFor(item: StagedItemState, shared: SharedBatchMetadata): String =
  item.localNoteOverride ?: shared.note

fun computeSavePlanSummary(state: ImportSessionState): SavePlanSummary {
  var newCount = 0
  var mergeCount = 0
  var downloadingSelected = 0
  for (item in state.items) {
    if (!item.selected) continue
    when (item.media) {
      is StagedMediaState.Downloading -> downloadingSelected++
      is StagedMediaState.Failed -> Unit
      is StagedMediaState.Ready -> {
        if (item.isExactDuplicate) {
          if (item.duplicateAction == ImportDuplicateAction.MERGE_METADATA) {
            mergeCount++
          }
        } else if (item.duplicateAction != ImportDuplicateAction.SKIP) {
          newCount++
        }
      }
    }
  }
  return SavePlanSummary(
    newCount = newCount,
    mergeCount = mergeCount,
    downloadingSelectedCount = downloadingSelected,
  )
}

/**
 * Appends already-staged local files into [state], deduplicating by SHA-256.
 *
 * When a 1-image session promotes into a multi-image batch, any manual local tags/note stay on
 * image #1 while shared extractor metadata stays in `shared`.
 * Exact vault duplicates default to `MERGE_METADATA` (selected) when incoming metadata is attached,
 * or `SKIP` (deselected) when staging raw files with no extra metadata.
 */
fun appendReadyItems(
  state: ImportSessionState,
  incoming: List<StagedItemState>,
  hasAttachedMetadata: Boolean = false,
): ImportSessionState {
  val existingShas = state.items.mapNotNull { it.readyMedia?.sha256 }.toHashSet()
  val sessionHasMeta = hasAttachedMetadata ||
    state.shared.tags.isNotEmpty() ||
    state.shared.sources.isNotEmpty() ||
    state.shared.note.isNotBlank()

  val fresh = incoming.filter { item ->
    val sha = item.readyMedia?.sha256
    sha == null || existingShas.add(sha)
  }.map { item ->
    if (item.isExactDuplicate) {
      if (sessionHasMeta) {
        item.copy(selected = true, duplicateAction = ImportDuplicateAction.MERGE_METADATA)
      } else {
        item.copy(selected = false, duplicateAction = ImportDuplicateAction.SKIP)
      }
    } else {
      item.copy(selected = true, duplicateAction = ImportDuplicateAction.IMPORT_NEW)
    }
  }
  if (fresh.isEmpty()) return state

  val combined = state.items + fresh
  val nextActive = if (state.items.isEmpty()) 0 else state.clampedActiveIndex
  return state.copy(
    items = combined,
    activeItemIndex = nextActive,
  )
}

/**
 * Materializes progressive `Downloading` slots for a remote extraction result (e.g. a 1–4 image
 * Twitter/X post).
 *
 * - Empty session: tweet URL, artist tags, and tweet caption populate [SharedBatchMetadata].
 * - Non-empty session: URL, artist tags, and caption attach strictly onto the new items' local
 *   fields so two different tweets/sources in one session never cross-contaminate each other.
 * - Direct `/photo/N` URL (`photoIndex != null`): focuses photo #N and pre-selects only #N,
 *   keeping sibling photos 1 tap away in the filmstrip.
 */
fun beginRemoteExtractionSlots(
  state: ImportSessionState,
  result: SourceExtractionResult,
  resolvedSuggestedTags: List<DraftTag>,
  photoIndex: Int?,
  fromShareSheet: Boolean,
): Pair<ImportSessionState, List<Pair<String, RemoteImageCandidate>>> {
  val methodPrefix = if (fromShareSheet) "share_url" else "remote"
  val methodTag = "$methodPrefix:${result.backendName}"
  val attachToShared = state.items.isEmpty()

  val validFocusSlot = photoIndex?.let { it - 1 }?.takeIf { it in result.images.indices }
  val startIdx = state.items.size

  val slotPairs = ArrayList<Pair<String, RemoteImageCandidate>>(result.images.size)
  val newItems = result.images.mapIndexed { idx, candidate ->
    val slotId = nextUlid()
    slotPairs.add(slotId to candidate)
    val shouldSelect = validFocusSlot == null || idx == validFocusSlot
    StagedItemState(
      id = slotId,
      media = StagedMediaState.Downloading(
        candidate = candidate,
        backendName = result.backendName,
        extractorId = result.extractorId,
        importMethod = methodTag,
      ),
      originLabel = "${result.backendName} #${idx + 1}",
      altText = candidate.altText,
      importMethod = methodTag,
      selected = shouldSelect,
      localTags = if (attachToShared) emptyList() else resolvedSuggestedTags,
      localSources = if (attachToShared) emptyList() else result.canonicalSources,
      localNoteOverride = if (attachToShared) null else result.note,
    )
  }

  val nextShared = if (attachToShared) {
    state.shared.copy(
      tags = (state.shared.tags + resolvedSuggestedTags).distinctBy { it.stableKey },
      sources = (state.shared.sources + result.canonicalSources).distinct(),
      note = if (state.shared.note.isBlank() && !result.note.isNullOrBlank()) result.note else state.shared.note,
    )
  } else {
    state.shared
  }

  val nextActive = when {
    validFocusSlot != null -> startIdx + validFocusSlot
    state.items.isEmpty() -> 0
    else -> startIdx
  }

  val updated = state.copy(
    items = state.items + newItems,
    shared = nextShared,
    activeItemIndex = nextActive,
  )
  return updated to slotPairs
}

fun completeRemoteSlot(
  state: ImportSessionState,
  slotId: String,
  ready: StagedMediaState.Ready,
  duplicate: DuplicateMatch?,
): ImportSessionState {
  // If another already-ready item in the session has the exact same SHA-256, drop the duplicate slot.
  val duplicateInSession = state.items.any { it.id != slotId && it.readyMedia?.sha256 == ready.sha256 }
  if (duplicateInSession) {
    return removeItem(state, slotId)
  }

  val updatedItems = state.items.map { item ->
    if (item.id != slotId) {
      item
    } else {
      val isExact = duplicate?.isExactSha == true
      val hasMeta = effectiveTagsFor(item, state.shared).isNotEmpty() ||
        effectiveSourcesFor(item, state.shared).isNotEmpty() ||
        effectiveNoteFor(item, state.shared).isNotBlank()
      val nextAction = when {
        !isExact -> ImportDuplicateAction.IMPORT_NEW
        hasMeta -> ImportDuplicateAction.MERGE_METADATA
        else -> ImportDuplicateAction.SKIP
      }
      val nextSelected = if (isExact && !hasMeta) false else item.selected
      item.copy(
        media = ready,
        duplicate = duplicate,
        duplicateAction = nextAction,
        selected = nextSelected,
      )
    }
  }
  return state.copy(items = updatedItems)
}

fun failRemoteSlot(
  state: ImportSessionState,
  slotId: String,
  error: String,
): ImportSessionState {
  val updatedItems = state.items.map { item ->
    if (item.id != slotId) {
      item
    } else {
      val dl = item.media as? StagedMediaState.Downloading ?: return@map item
      item.copy(
        media = StagedMediaState.Failed(
          candidate = dl.candidate,
          backendName = dl.backendName,
          extractorId = dl.extractorId,
          importMethod = dl.importMethod,
          error = error,
        ),
        selected = false,
      )
    }
  }
  return state.copy(items = updatedItems)
}

fun markSlotDownloading(state: ImportSessionState, slotId: String): ImportSessionState {
  val updatedItems = state.items.map { item ->
    if (item.id != slotId) {
      item
    } else {
      val failed = item.media as? StagedMediaState.Failed ?: return@map item
      item.copy(
        media = StagedMediaState.Downloading(
          candidate = failed.candidate,
          backendName = failed.backendName,
          extractorId = failed.extractorId,
          importMethod = failed.importMethod,
        ),
        selected = true,
      )
    }
  }
  return state.copy(items = updatedItems)
}

fun removeItem(state: ImportSessionState, itemId: String): ImportSessionState {
  val idx = state.items.indexOfFirst { it.id == itemId }
  if (idx < 0) return state
  val remaining = state.items.filterNot { it.id == itemId }
  val nextActive = when {
    remaining.isEmpty() -> 0
    state.clampedActiveIndex >= remaining.size -> remaining.lastIndex
    idx < state.clampedActiveIndex -> (state.clampedActiveIndex - 1).coerceAtLeast(0)
    else -> state.clampedActiveIndex
  }
  return state.copy(
    items = remaining,
    activeItemIndex = nextActive,
  )
}

fun toggleItemSelected(state: ImportSessionState, itemId: String): ImportSessionState {
  val updatedItems = state.items.map { item ->
    if (item.id != itemId) {
      item
    } else {
      val nextSel = !item.selected
      val nextDupAction = when {
        !item.isExactDuplicate -> ImportDuplicateAction.IMPORT_NEW
        nextSel -> ImportDuplicateAction.MERGE_METADATA
        else -> ImportDuplicateAction.SKIP
      }
      item.copy(selected = nextSel, duplicateAction = nextDupAction)
    }
  }
  return state.copy(items = updatedItems)
}

fun setDuplicateAction(
  state: ImportSessionState,
  itemId: String,
  action: ImportDuplicateAction,
): ImportSessionState {
  val updatedItems = state.items.map { item ->
    if (item.id != itemId) {
      item
    } else {
      item.copy(
        duplicateAction = action,
        selected = action != ImportDuplicateAction.SKIP,
      )
    }
  }
  return state.copy(items = updatedItems)
}

fun selectAllItems(state: ImportSessionState): ImportSessionState =
  state.copy(
    items = state.items.map { item ->
      if (item.media is StagedMediaState.Failed) {
        item
      } else if (item.isExactDuplicate) {
        item.copy(selected = true, duplicateAction = ImportDuplicateAction.MERGE_METADATA)
      } else {
        item.copy(selected = true, duplicateAction = ImportDuplicateAction.IMPORT_NEW)
      }
    },
  )

fun selectOnlyItem(state: ImportSessionState, itemId: String): ImportSessionState =
  state.copy(
    items = state.items.map { item ->
      val keep = item.id == itemId && item.media !is StagedMediaState.Failed
      if (item.isExactDuplicate) {
        item.copy(
          selected = keep,
          duplicateAction = if (keep) ImportDuplicateAction.MERGE_METADATA else ImportDuplicateAction.SKIP,
        )
      } else {
        item.copy(selected = keep)
      }
    },
  )

fun addTagsToScope(state: ImportSessionState, incoming: List<DraftTag>): ImportSessionState {
  if (incoming.isEmpty()) return state
  return when (state.effectiveScope) {
    ImportEditScope.SINGLE, ImportEditScope.ALL_SELECTED -> {
      val merged = (state.shared.tags + incoming).distinctBy { it.stableKey }
      val addedKeys = incoming.mapTo(HashSet()) { it.stableKey }
      // If a user explicitly re-adds a tag to shared scope, un-exclude it on active items.
      val updatedItems = if (state.effectiveScope == ImportEditScope.SINGLE) {
        state.items.map { it.copy(excludedSharedTagKeys = it.excludedSharedTagKeys - addedKeys) }
      } else {
        state.items
      }
      state.copy(
        shared = state.shared.copy(tags = merged),
        items = updatedItems,
      )
    }

    ImportEditScope.PER_IMAGE -> {
      val active = state.activeItem ?: return state
      val sharedKeys = state.shared.tags.mapTo(HashSet()) { it.stableKey }
      val incomingKeys = incoming.mapTo(HashSet()) { it.stableKey }
      val toRestore = incomingKeys intersect active.excludedSharedTagKeys
      val localToAdd = incoming.filterNot { it.stableKey in sharedKeys }
      val updated = active.copy(
        excludedSharedTagKeys = active.excludedSharedTagKeys - toRestore,
        localTags = (active.localTags + localToAdd).distinctBy { it.stableKey },
      )
      state.replaceItem(updated)
    }
  }
}

fun removeTagFromScope(state: ImportSessionState, stableKey: String): ImportSessionState {
  return when (state.effectiveScope) {
    ImportEditScope.SINGLE -> {
      val active = state.activeItem
      val updatedItems = if (active != null) {
        state.items.map { item ->
          item.copy(
            localTags = item.localTags.filterNot { it.stableKey == stableKey },
            excludedSharedTagKeys = item.excludedSharedTagKeys - stableKey,
          )
        }
      } else {
        state.items
      }
      state.copy(
        shared = state.shared.copy(tags = state.shared.tags.filterNot { it.stableKey == stableKey }),
        items = updatedItems,
      )
    }

    ImportEditScope.ALL_SELECTED -> {
      state.copy(
        shared = state.shared.copy(tags = state.shared.tags.filterNot { it.stableKey == stableKey }),
        items = state.items.map { it.copy(excludedSharedTagKeys = it.excludedSharedTagKeys - stableKey) },
      )
    }

    ImportEditScope.PER_IMAGE -> {
      val active = state.activeItem ?: return state
      val isLocal = active.localTags.any { it.stableKey == stableKey }
      val isShared = state.shared.tags.any { it.stableKey == stableKey }
      val updated = active.copy(
        localTags = if (isLocal) active.localTags.filterNot { it.stableKey == stableKey } else active.localTags,
        excludedSharedTagKeys = if (isShared) active.excludedSharedTagKeys + stableKey else active.excludedSharedTagKeys,
      )
      state.replaceItem(updated)
    }
  }
}

fun addSourceToScope(state: ImportSessionState, rawUrl: String): ImportSessionState {
  val clean = normalizeUrl(rawUrl)
  if (clean.isEmpty()) return state
  return when (state.effectiveScope) {
    ImportEditScope.SINGLE, ImportEditScope.ALL_SELECTED -> {
      state.copy(
        shared = state.shared.copy(sources = (state.shared.sources + clean).distinct()),
        items = if (state.effectiveScope == ImportEditScope.SINGLE) {
          state.items.map { it.copy(excludedSharedSources = it.excludedSharedSources - clean) }
        } else {
          state.items
        },
      )
    }

    ImportEditScope.PER_IMAGE -> {
      val active = state.activeItem ?: return state
      val inShared = clean in state.shared.sources
      val updated = active.copy(
        excludedSharedSources = active.excludedSharedSources - clean,
        localSources = if (inShared) active.localSources else (active.localSources + clean).distinct(),
      )
      state.replaceItem(updated)
    }
  }
}

fun removeSourceFromScope(state: ImportSessionState, url: String): ImportSessionState {
  return when (state.effectiveScope) {
    ImportEditScope.SINGLE -> {
      state.copy(
        shared = state.shared.copy(sources = state.shared.sources - url),
        items = state.items.map {
          it.copy(
            localSources = it.localSources - url,
            excludedSharedSources = it.excludedSharedSources - url,
          )
        },
      )
    }

    ImportEditScope.ALL_SELECTED -> {
      state.copy(
        shared = state.shared.copy(sources = state.shared.sources - url),
        items = state.items.map { it.copy(excludedSharedSources = it.excludedSharedSources - url) },
      )
    }

    ImportEditScope.PER_IMAGE -> {
      val active = state.activeItem ?: return state
      val inShared = url in state.shared.sources
      val updated = active.copy(
        localSources = active.localSources - url,
        excludedSharedSources = if (inShared) active.excludedSharedSources + url else active.excludedSharedSources,
      )
      state.replaceItem(updated)
    }
  }
}

fun updateNoteInScope(state: ImportSessionState, newNote: String): ImportSessionState {
  return when (state.effectiveScope) {
    ImportEditScope.SINGLE -> {
      state.copy(
        shared = state.shared.copy(note = newNote),
        items = state.items.map { it.copy(localNoteOverride = null) },
      )
    }

    ImportEditScope.ALL_SELECTED -> {
      state.copy(shared = state.shared.copy(note = newNote))
    }

    ImportEditScope.PER_IMAGE -> {
      val active = state.activeItem ?: return state
      val override = if (newNote == state.shared.note) null else newNote
      state.replaceItem(active.copy(localNoteOverride = override))
    }
  }
}

fun appendAltTextToActiveNote(state: ImportSessionState): ImportSessionState {
  val active = state.activeItem ?: return state
  val alt = active.altText?.trim()?.takeIf { it.isNotEmpty() } ?: return state
  val current = effectiveNoteFor(active, state.shared).trim()
  if (alt in current) return state
  val combined = if (current.isEmpty()) alt else "$current\n\nAlt: $alt"
  return if (state.items.size <= 1) {
    state.copy(shared = state.shared.copy(note = combined))
  } else {
    state.replaceItem(active.copy(localNoteOverride = combined))
  }
}

fun buildBatchImportRequests(
  state: ImportSessionState,
  extraDraftTagsInCurrentScope: List<DraftTag> = emptyList(),
  extraSourceInCurrentScope: String? = null,
): List<BatchImportRequest> {
  var finalized = state
  if (extraDraftTagsInCurrentScope.isNotEmpty()) {
    finalized = addTagsToScope(finalized, extraDraftTagsInCurrentScope)
  }
  if (!extraSourceInCurrentScope.isNullOrBlank()) {
    finalized = addSourceToScope(finalized, extraSourceInCurrentScope)
  }

  return finalized.items.mapNotNull { item ->
    if (!item.selected) return@mapNotNull null
    val ready = item.readyMedia ?: return@mapNotNull null
    if (item.isExactDuplicate && item.duplicateAction == ImportDuplicateAction.SKIP) {
      return@mapNotNull null
    }
    BatchImportRequest(
      sourceFile = ready.localFile,
      mimeTypeHint = ready.mimeType,
      originalFilename = ready.originalFilename,
      dimensionsHint = ImageDimensions(ready.width, ready.height),
      tags = effectiveTagsFor(item, finalized.shared).map { it.toBatchImportTagDraft() },
      sources = effectiveSourcesFor(item, finalized.shared),
      note = effectiveNoteFor(item, finalized.shared),
      importMethod = item.importMethod,
      duplicateAction = item.duplicateAction,
    )
  }
}

private fun ImportSessionState.replaceItem(updated: StagedItemState): ImportSessionState =
  copy(items = items.map { if (it.id == updated.id) updated else it })

fun ResolvedAutoTagSuggestion.toDraftTag(
  modelId: String,
  namespaceOverride: TagNamespace? = null,
): DraftTag {
  val provenance = TagProvenance.AutoTagger(modelId = modelId, confidence = confidence)
  return if (namespaceOverride == null && matchedTag != null) {
    DraftTag.Existing(matchedTag, provenance)
  } else {
    val targetNs = namespaceOverride ?: effectiveNamespace
    DraftTag.Pending(
      input = ParsedTagInput(explicitNamespace = targetNs, name = effectiveName),
      provenance = provenance,
    )
  }
}

fun updateItemAutoTag(
  state: ImportSessionState,
  itemId: String,
  transform: (StagedItemState) -> StagedItemState,
): ImportSessionState =
  state.copy(items = state.items.map { if (it.id == itemId) transform(it) else it })

fun addTagsToSpecificItem(
  state: ImportSessionState,
  itemId: String,
  incoming: List<DraftTag>,
): ImportSessionState {
  if (incoming.isEmpty()) return state
  if (state.items.size <= 1) {
    return addTagsToScope(state, incoming)
  }
  val target = state.items.firstOrNull { it.id == itemId } ?: return state
  val sharedKeys = state.shared.tags.mapTo(HashSet()) { it.stableKey }
  val incomingKeys = incoming.mapTo(HashSet()) { it.stableKey }
  val restored = incomingKeys intersect target.excludedSharedTagKeys
  val localToAdd = incoming.filterNot { it.stableKey in sharedKeys }
  val updated = target.copy(
    excludedSharedTagKeys = target.excludedSharedTagKeys - restored,
    localTags = (target.localTags + localToAdd).distinctBy { it.stableKey },
  )
  return state.replaceItem(updated)
}
