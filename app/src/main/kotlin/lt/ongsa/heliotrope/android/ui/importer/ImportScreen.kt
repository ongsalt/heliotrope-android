package lt.ongsa.heliotrope.android.ui.importer

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.autotag.AutoTagJobState
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.autotag.AutoTagMode
import lt.ongsa.heliotrope.android.data.autotag.VaultTagLookupIndex
import lt.ongsa.heliotrope.android.data.autotag.resolveAutoTagSuggestions
import lt.ongsa.heliotrope.android.data.remote.ExtractionStatus
import lt.ongsa.heliotrope.android.data.remote.RemoteImageCandidate
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.repository.BatchImportResult
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.extractUrlsFromText
import lt.ongsa.heliotrope.android.domain.util.mimeForExtension
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.domain.util.parseTweetRef
import lt.ongsa.heliotrope.android.domain.util.suggestArtistTagFromUrl
import lt.ongsa.heliotrope.android.ui.components.AutoTagSuggestionsTray
import lt.ongsa.heliotrope.android.ui.components.HeliotropeTopAppBar
import lt.ongsa.heliotrope.android.ui.components.SourcesEditorSection
import lt.ongsa.heliotrope.android.ui.detail.FullscreenZoomableImage
import lt.ongsa.heliotrope.android.ui.theme.TactileButton
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.theme.TactileOutlinedButton
import lt.ongsa.heliotrope.android.ui.theme.TactileSegmentedButton
import lt.ongsa.heliotrope.android.ui.theme.TactileTextButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
  sessionId: Long,
  repository: VaultRepository,
  sourceExtractors: SourceExtractorRegistry,
  autoTagManager: AutoTagManager,
  initialShare: IncomingSharePayload?,
  appendedShare: IncomingSharePayload?,
  onConsumeAppendedShare: () -> Unit,
  isTopLayer: Boolean,
  onOpenAutoTagSettings: () -> Unit,
  onBackOwnershipChanged: (Boolean) -> Unit,
  onHasUnsavedWorkChanged: (Boolean) -> Unit,
  onRegisterGesturePopGuard: ((() -> Boolean)?) -> Unit,
  onBack: () -> Unit,
  onSaved: (BatchImportResult, launchedFromShare: Boolean) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val configuration = LocalConfiguration.current
  val maxPreviewHeight = (configuration.screenHeightDp * 0.36f).coerceIn(200f, 340f).dp
  val launchedFromShare = remember(sessionId) { initialShare != null }

  val stagingDir = remember(sessionId) {
    File(context.cacheDir, "import_staging/$sessionId")
  }

  var session by remember(sessionId) { mutableStateOf(ImportSessionState()) }
  var tagInput by remember(sessionId) { mutableStateOf("") }
  var tagSuggestions by remember(sessionId) { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var sourceInput by remember(sessionId) { mutableStateOf("") }

  var isStaging by remember(sessionId) { mutableStateOf(false) }
  var isFetchingRemote by remember(sessionId) { mutableStateOf(false) }
  var isSaving by remember(sessionId) { mutableStateOf(false) }
  var statusBanner by remember(sessionId) { mutableStateOf<String?>(null) }
  var errorBanner by remember(sessionId) { mutableStateOf<String?>(null) }
  var showAutoTagBanner by remember(sessionId) { mutableStateOf(true) }

  var showAddMenu by remember(sessionId) { mutableStateOf(false) }
  var showDiscardDialog by remember(sessionId) { mutableStateOf(false) }
  var showDuplicateDiffForItemId by remember(sessionId) { mutableStateOf<String?>(null) }
  var fullscreenFile by remember(sessionId) { mutableStateOf<File?>(null) }

  val revision by repository.revision.collectAsState()
  val autoTagSettings by autoTagManager.preferences.settings.collectAsState()
  val activeTagger = remember(autoTagSettings.activeModelId, autoTagSettings.useGpu, autoTagSettings.gpuPriority) {
    autoTagManager.activeTagger(autoTagSettings)
  }
  var vaultLookup by remember(sessionId) {
    mutableStateOf(autoTagManager.getCachedVaultLookup() ?: VaultTagLookupIndex(emptyList()))
  }
  val autoTagJobs = remember(sessionId) { HashMap<String, Job>() }

  LaunchedEffect(revision) {
    vaultLookup = autoTagManager.getOrRefreshVaultLookup(repository, revision)
  }

  DisposableEffect(stagingDir) {
    onDispose {
      autoTagJobs.values.forEach { it.cancel() }
      autoTagJobs.clear()
      onBackOwnershipChanged(false)
      onHasUnsavedWorkChanged(false)
      onRegisterGesturePopGuard(null)
      stagingDir.deleteRecursively()
    }
  }

  val hasUnsavedWork = session.hasUnsavedWork || tagInput.isNotBlank() || sourceInput.isNotBlank()
  // Only claim exclusive Back ownership while an in-page overlay/modal is open so both OS
  // predictive back and in-page rightward swipe stay active 1:1 on the Import page itself.
  val hasBlockingOverlay = fullscreenFile != null || showDuplicateDiffForItemId != null || showDiscardDialog

  LaunchedEffect(hasUnsavedWork) {
    onHasUnsavedWorkChanged(hasUnsavedWork)
    onRegisterGesturePopGuard {
      if (hasUnsavedWork) {
        showDiscardDialog = true
        false
      } else {
        true
      }
    }
  }
  LaunchedEffect(hasBlockingOverlay) {
    onBackOwnershipChanged(hasBlockingOverlay)
  }

  fun requestExit() {
    when {
      fullscreenFile != null -> fullscreenFile = null
      showDuplicateDiffForItemId != null -> showDuplicateDiffForItemId = null
      showDiscardDialog -> showDiscardDialog = false
      hasUnsavedWork -> showDiscardDialog = true
      else -> onBack()
    }
  }

  BackHandler(enabled = isTopLayer && hasBlockingOverlay) {
    requestExit()
  }

  // Read-only draft resolution: checks existing vault tags & aliases with ZERO op-log writes!
  suspend fun resolveDraftTags(
    inputs: List<ParsedTagInput>,
    provenance: TagProvenance,
  ): List<DraftTag> {
    if (inputs.isEmpty()) return emptyList()
    return inputs.map { parsed ->
      val existing = repository.findExistingTag(parsed)
      if (existing != null) {
        DraftTag.Existing(existing, provenance)
      } else {
        DraftTag.Pending(parsed, provenance)
      }
    }.distinctBy { it.stableKey }
  }

  fun launchSlotDownload(
    slotId: String,
    candidate: RemoteImageCandidate,
    extractorId: String,
    backendName: String,
  ) {
    scope.launch {
      val tmp = File(stagingDir, "remote_${nextUlid()}_${candidate.index}.${candidate.ext}")
      val dl = sourceExtractors.downloadImage(candidate, tmp)
      val file = dl.getOrNull()
      if (file == null) {
        val reason = dl.exceptionOrNull()?.message ?: "Download failed"
        session = failRemoteSlot(session, slotId, reason)
        return@launch
      }
      val staged = stageDownloadedFileInPlace(
        file = file,
        mimeTypeHint = mimeForExtension(candidate.ext),
        originalFilename = "${extractorId}_${candidate.index}.${candidate.ext}",
        findExistingPost = { sha -> repository.getPostDetail(sha) },
      )
      if (staged == null) {
        session = failRemoteSlot(session, slotId, "Failed to read downloaded image")
        return@launch
      }
      val (ready, duplicate) = staged
      session = completeRemoteSlot(session, slotId, ready, duplicate)
    }
  }

  suspend fun runRemoteExtraction(inputUrl: String, fromShareSheet: Boolean = false) {
    isFetchingRemote = true
    errorBanner = null
    val photoIndex = parseTweetRef(inputUrl)?.photoIndex
    statusBanner = "Extracting images via ${sourceExtractors.findExtractor(inputUrl)?.displayName ?: "provider"}..."
    try {
      val result = sourceExtractors.extract(inputUrl)
      if (result == null) {
        errorBanner = "No remote extractor supports this URL — pick the image manually below."
        statusBanner = null
        return
      }

      val resolvedSuggested = resolveDraftTags(
        inputs = result.suggestedTags,
        provenance = TagProvenance.SourceExtractor(result.extractorId),
      )

      when (result.status) {
        ExtractionStatus.OK -> {
          val (nextSession, slots) = beginRemoteExtractionSlots(
            state = session,
            result = result,
            resolvedSuggestedTags = resolvedSuggested,
            photoIndex = photoIndex,
            fromShareSheet = fromShareSheet,
          )
          session = nextSession
          statusBanner = buildString {
            append("Found ${slots.size} image${if (slots.size == 1) "" else "s"} via ${result.backendName}.")
            if (photoIndex != null && slots.size > 1) append(" Focused photo #$photoIndex.")
            if (result.hasUnsupportedMedia) append(" (Video/GIF attachments skipped.)")
          }
          // Stream each slot in parallel; images appear progressively as each download completes.
          for ((slotId, candidate) in slots) {
            launchSlotDownload(
              slotId = slotId,
              candidate = candidate,
              extractorId = result.extractorId,
              backendName = result.backendName,
            )
          }
        }

        ExtractionStatus.NEEDS_AUTH -> {
          if (session.items.isEmpty()) {
            session = session.copy(
              shared = session.shared.copy(
                sources = (session.shared.sources + result.canonicalSources).distinct(),
                tags = (session.shared.tags + resolvedSuggested).distinctBy { it.stableKey },
                note = if (session.shared.note.isBlank() && !result.note.isNullOrBlank()) result.note else session.shared.note,
              ),
            )
          }
          statusBanner = null
          errorBanner = "This post requires authentication (NSFW/age-gated or protected). Source URL and artist tag are pre-filled — pick the saved image manually below."
        }

        ExtractionStatus.NO_IMAGES -> {
          if (session.items.isEmpty()) {
            session = session.copy(
              shared = session.shared.copy(
                sources = (session.shared.sources + result.canonicalSources).distinct(),
                tags = (session.shared.tags + resolvedSuggested).distinctBy { it.stableKey },
                note = if (session.shared.note.isBlank() && !result.note.isNullOrBlank()) result.note else session.shared.note,
              ),
            )
          }
          statusBanner = null
          errorBanner = if (result.hasUnsupportedMedia) {
            "This post only contains video/GIF (no static images)."
          } else {
            "No images found in this post."
          }
        }

        else -> {
          if (session.items.isEmpty()) {
            session = session.copy(
              shared = session.shared.copy(
                sources = (session.shared.sources + result.canonicalSources).distinct(),
                tags = (session.shared.tags + resolvedSuggested).distinctBy { it.stableKey },
              ),
            )
          }
          statusBanner = null
          errorBanner = "Remote fetch failed (${result.error ?: result.status}). Source URL is pre-filled — pick the image manually below."
        }
      }
    } finally {
      isFetchingRemote = false
    }
  }

  suspend fun ingestSharePayload(payload: IncomingSharePayload) {
    val sharedText = payload.sharedText
    val extractedUrls = if (!sharedText.isNullOrBlank()) extractUrlsFromText(sharedText) else emptyList()
    val artistHints = resolveDraftTags(
      inputs = extractedUrls.mapNotNull(::suggestArtistTagFromUrl),
      provenance = TagProvenance.SourceExtractor("url"),
    )
    val hasIncomingMeta = extractedUrls.isNotEmpty() || artistHints.isNotEmpty() ||
      (!sharedText.isNullOrBlank() && extractedUrls.isEmpty())

    if (payload.imageUris.isNotEmpty()) {
      isStaging = true
      var failedCount = 0
      val staged = payload.imageUris.mapNotNull { uri ->
        stageContentUriToItem(
          context = context,
          uri = uri,
          stagingDir = stagingDir,
          importMethod = "share_image",
          findExistingPost = { sha -> repository.getPostDetail(sha) },
        ).also { if (it == null) failedCount++ }
      }
      isStaging = false

      if (session.items.isEmpty()) {
        session = session.copy(
          shared = session.shared.copy(
            sources = (session.shared.sources + extractedUrls).distinct(),
            tags = (session.shared.tags + artistHints).distinctBy { it.stableKey },
            note = if (extractedUrls.isEmpty() && !sharedText.isNullOrBlank() && session.shared.note.isBlank()) {
              sharedText
            } else {
              session.shared.note
            },
          ),
        )
        session = appendReadyItems(session, staged, hasAttachedMetadata = hasIncomingMeta)
      } else {
        // Attach shared text metadata strictly to the newly appended items so existing items stay untouched.
        val annotated = staged.map { item ->
          item.copy(
            localSources = extractedUrls,
            localTags = artistHints,
            localNoteOverride = if (extractedUrls.isEmpty() && !sharedText.isNullOrBlank()) sharedText else null,
          )
        }
        session = appendReadyItems(session, annotated, hasAttachedMetadata = hasIncomingMeta)
      }

      if (failedCount > 0) {
        errorBanner = "Skipped $failedCount unreadable image${if (failedCount == 1) "" else "s"}."
      }
      return
    }

    if (!sharedText.isNullOrBlank()) {
      if (extractedUrls.isNotEmpty()) {
        val extractable = extractedUrls.firstOrNull { sourceExtractors.canExtract(it) }
        if (extractable != null) {
          runRemoteExtraction(extractable, fromShareSheet = true)
        } else {
          session = session.copy(
            shared = session.shared.copy(
              sources = (session.shared.sources + extractedUrls).distinct(),
              tags = (session.shared.tags + artistHints).distinctBy { it.stableKey },
            ),
          )
          statusBanner = "Shared URL added. Pick an image below to attach."
        }
      } else if (session.shared.note.isBlank()) {
        session = session.copy(shared = session.shared.copy(note = sharedText))
      }
    }
  }

  LaunchedEffect(sessionId) {
    val payload = initialShare ?: return@LaunchedEffect
    ingestSharePayload(payload)
  }

  LaunchedEffect(appendedShare?.id) {
    val payload = appendedShare ?: return@LaunchedEffect
    onConsumeAppendedShare()
    ingestSharePayload(payload)
  }

  val activeScope = session.effectiveScope
  val activeItem = session.activeItem

  fun triggerAutoTagForItem(
    item: StagedItemState,
    priority: Int,
    forceRefresh: Boolean = false,
  ) {
    val tagger = activeTagger ?: return
    val ready = item.readyMedia ?: return
    autoTagJobs.remove(item.id)?.cancel()

    val cached = if (!forceRefresh) autoTagManager.queue.getCached(ready.sha256, tagger.modelId) else null
    if (cached != null) {
      session = updateItemAutoTag(session, item.id) { cur ->
        cur.copy(autoTagState = AutoTagJobState.Ready(cached))
      }
      if (autoTagSettings.mode == AutoTagMode.AUTO_ACCEPT && item.autoAcceptAppliedForModelId != cached.modelId) {
        val currentItem = session.items.firstOrNull { it.id == item.id }
        if (currentItem != null) {
          val existingKeys = effectiveTagsFor(currentItem, session.shared).mapTo(HashSet()) { it.stableKey }
          val autoAccepted = resolveAutoTagSuggestions(
            predictionSet = cached,
            settings = autoTagSettings,
            vaultLookup = vaultLookup,
            threshold = autoTagSettings.autoAcceptThreshold,
            excludedTagKeys = existingKeys,
            dismissedKeys = currentItem.dismissedSuggestionKeys,
          ).map { it.toDraftTag(cached.modelId) }
          session = addTagsToSpecificItem(session, item.id, autoAccepted)
          session = updateItemAutoTag(session, item.id) { it.copy(autoAcceptAppliedForModelId = cached.modelId) }
        }
      }
      return
    }

    session = updateItemAutoTag(session, item.id) {
      it.copy(autoTagState = if (priority == 0) AutoTagJobState.Running else AutoTagJobState.Queued)
    }
    autoTagJobs[item.id] = scope.launch {
      try {
        val res = autoTagManager.queue.runOrGetCached(
          sha256 = ready.sha256,
          file = ready.localFile,
          tagger = tagger,
          priority = priority,
          forceRefresh = forceRefresh,
        )
        res.onSuccess { predSet ->
          session = updateItemAutoTag(session, item.id) { it.copy(autoTagState = AutoTagJobState.Ready(predSet)) }
          val currentSettings = autoTagManager.preferences.settings.value
          if (currentSettings.mode == AutoTagMode.AUTO_ACCEPT) {
            val currentItem = session.items.firstOrNull { it.id == item.id }
            if (currentItem != null && currentItem.autoAcceptAppliedForModelId != predSet.modelId) {
              val existingKeys = effectiveTagsFor(currentItem, session.shared).mapTo(HashSet()) { it.stableKey }
              val autoAccepted = resolveAutoTagSuggestions(
                predictionSet = predSet,
                settings = currentSettings,
                vaultLookup = vaultLookup,
                threshold = currentSettings.autoAcceptThreshold,
                excludedTagKeys = existingKeys,
                dismissedKeys = currentItem.dismissedSuggestionKeys,
              ).map { it.toDraftTag(predSet.modelId) }
              session = addTagsToSpecificItem(session, item.id, autoAccepted)
              session = updateItemAutoTag(session, item.id) { it.copy(autoAcceptAppliedForModelId = predSet.modelId) }
            }
          }
        }.onFailure { err ->
          session = updateItemAutoTag(session, item.id) {
            it.copy(autoTagState = AutoTagJobState.Failed(err.message ?: "Inference failed"))
          }
        }
      } catch (ce: CancellationException) {
        throw ce
      } finally {
        autoTagJobs.remove(item.id)
      }
    }
  }

  // Prioritize active image in queue when swiping through batch pager.
  LaunchedEffect(session.clampedActiveIndex, activeTagger?.modelId) {
    val tagger = activeTagger ?: return@LaunchedEffect
    val sha = session.activeItem?.readyMedia?.sha256 ?: return@LaunchedEffect
    autoTagManager.queue.prioritize(sha, tagger.modelId, newPriority = 0)
  }

  // Auto-enqueue selected ready items when an active classifier is configured and mode != MANUAL;
  // cancel queued work immediately if an item is unchecked or removed.
  LaunchedEffect(session.items.map { Triple(it.id, it.selected, it.readyMedia?.sha256) }, activeTagger?.modelId, autoTagSettings.mode) {
    val activeIds = session.items.mapTo(HashSet()) { it.id }
    val removedKeys = autoTagJobs.keys.filterNot { it in activeIds }
    removedKeys.forEach { id -> autoTagJobs.remove(id)?.cancel() }

    val tagger = activeTagger
    if (tagger == null) {
      autoTagJobs.values.forEach { it.cancel() }
      autoTagJobs.clear()
      return@LaunchedEffect
    }

    session.items.forEachIndexed { idx, item ->
      if (!item.selected) {
        autoTagJobs.remove(item.id)?.cancel()
        if (item.autoTagState is AutoTagJobState.Queued || item.autoTagState is AutoTagJobState.Running) {
          session = updateItemAutoTag(session, item.id) { it.copy(autoTagState = AutoTagJobState.Idle) }
        }
        return@forEachIndexed
      }
      if (item.readyMedia == null) return@forEachIndexed
      val alreadyMatchesModel = (item.autoTagState as? AutoTagJobState.Ready)?.predictionSet?.modelId == tagger.modelId
      if (alreadyMatchesModel) return@forEachIndexed
      if (item.id in autoTagJobs) return@forEachIndexed
      if (autoTagSettings.mode != AutoTagMode.MANUAL) {
        val priority = if (idx == session.clampedActiveIndex) 0 else 10 + idx
        triggerAutoTagForItem(item, priority = priority, forceRefresh = false)
      } else if (item.autoTagState is AutoTagJobState.Ready) {
        session = updateItemAutoTag(session, item.id) { it.copy(autoTagState = AutoTagJobState.Idle) }
      }
    }
  }

  // Compute visible tags/sources/note for the currently selected scope.
  val scopeInheritedTags: List<DraftTag>
  val scopeLocalTags: List<DraftTag>
  val scopeSources: List<String>
  val scopeNote: String
  val tagSectionTitle: String
  val noteSectionTitle: String

  when (activeScope) {
    ImportEditScope.SINGLE -> {
      scopeInheritedTags = emptyList()
      scopeLocalTags = if (activeItem != null) {
        effectiveTagsFor(activeItem, session.shared)
      } else {
        session.shared.tags
      }
      scopeSources = if (activeItem != null) {
        effectiveSourcesFor(activeItem, session.shared)
      } else {
        session.shared.sources
      }
      scopeNote = if (activeItem != null) {
        effectiveNoteFor(activeItem, session.shared)
      } else {
        session.shared.note
      }
      tagSectionTitle = "Tags (${scopeLocalTags.size})"
      noteSectionTitle = "Note (optional)"
    }

    ImportEditScope.PER_IMAGE -> {
      val item = activeItem
      scopeInheritedTags = if (item != null) {
        session.shared.tags.filterNot { it.stableKey in item.excludedSharedTagKeys }
      } else {
        emptyList()
      }
      scopeLocalTags = item?.localTags.orEmpty()
      scopeSources = if (item != null) effectiveSourcesFor(item, session.shared) else emptyList()
      scopeNote = if (item != null) effectiveNoteFor(item, session.shared) else ""
      val totalCount = (scopeInheritedTags + scopeLocalTags).distinctBy { it.stableKey }.size
      tagSectionTitle = "Tags for #${session.clampedActiveIndex + 1} ($totalCount)"
      noteSectionTitle = "Note for #${session.clampedActiveIndex + 1}"
    }

    ImportEditScope.ALL_SELECTED -> {
      scopeInheritedTags = emptyList()
      scopeLocalTags = session.shared.tags
      scopeSources = session.shared.sources
      scopeNote = session.shared.note
      tagSectionTitle = "Shared tags (${scopeLocalTags.size})"
      noteSectionTitle = "Shared note"
    }
  }

  LaunchedEffect(tagInput, scopeInheritedTags, scopeLocalTags) {
    val currentToken = tagInput.substringAfterLast(' ').trim()
    val chosenKeys = (scopeInheritedTags + scopeLocalTags).mapTo(HashSet()) { it.stableKey }
    tagSuggestions = if (currentToken.isNotEmpty()) {
      repository.suggestTags(currentToken, limit = 12).filter { "id:${it.tag.id}" !in chosenKeys }
    } else {
      emptyList()
    }
  }

  val photoPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 25),
  ) { uris ->
    if (uris.isEmpty()) return@rememberLauncherForActivityResult
    scope.launch {
      isStaging = true
      var failedCount = 0
      val staged = uris.mapNotNull { uri ->
        stageContentUriToItem(
          context = context,
          uri = uri,
          stagingDir = stagingDir,
          importMethod = "photo_picker",
          findExistingPost = { sha -> repository.getPostDetail(sha) },
        ).also { if (it == null) failedCount++ }
      }
      session = appendReadyItems(session, staged)
      isStaging = false
      if (failedCount > 0) {
        errorBanner = "Skipped $failedCount unreadable image${if (failedCount == 1) "" else "s"}."
      }
    }
  }

  val rawFilePickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenMultipleDocuments(),
  ) { uris ->
    if (uris.isEmpty()) return@rememberLauncherForActivityResult
    scope.launch {
      isStaging = true
      var failedCount = 0
      val staged = uris.mapNotNull { uri ->
        stageContentUriToItem(
          context = context,
          uri = uri,
          stagingDir = stagingDir,
          importMethod = "raw_files",
          findExistingPost = { sha -> repository.getPostDetail(sha) },
        ).also { if (it == null) failedCount++ }
      }
      session = appendReadyItems(session, staged)
      isStaging = false
      if (failedCount > 0) {
        errorBanner = "Skipped $failedCount unreadable image${if (failedCount == 1) "" else "s"}."
      }
    }
  }

  fun launchPhotoPicker() {
    photoPickerLauncher.launch(
      PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
    )
  }

  fun launchRawFilePicker() {
    rawFilePickerLauncher.launch(arrayOf("image/*"))
  }

  fun commitTagInput(raw: String = tagInput) {
    val parsed = parseTagInputs(raw)
    if (parsed.isEmpty()) return
    tagInput = ""
    scope.launch {
      val resolved = resolveDraftTags(parsed, TagProvenance.Manual)
      session = addTagsToScope(session, resolved)
    }
  }

  fun commitSourceInput(): String? {
    val raw = sourceInput.trim()
    val clean = normalizeUrl(raw)
    if (clean.isEmpty()) return null
    session = addSourceToScope(session, clean)
    suggestArtistTagFromUrl(raw)?.let { suggested ->
      scope.launch {
        val resolved = resolveDraftTags(listOf(suggested), TagProvenance.SourceExtractor("url"))
        session = addTagsToScope(session, resolved)
      }
    }
    sourceInput = ""
    return raw
  }

  val activeExtractableCandidate = remember(sourceInput, scopeSources) {
    val fromInput = sourceInput.trim().takeIf { sourceExtractors.canExtract(it) }
    fromInput ?: scopeSources.firstOrNull { sourceExtractors.canExtract(it) }
  }
  val fetchProviderLabel = remember(activeExtractableCandidate) {
    activeExtractableCandidate?.let { sourceExtractors.findExtractor(it)?.displayName }
  }

  val savePlan = remember(session) { computeSavePlanSummary(session) }
  val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

  Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
      modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
      topBar = {
        HeliotropeTopAppBar(
          scrollBehavior = scrollBehavior,
          onBack = ::requestExit,
          title = {
            Text(
              text = when {
                session.items.size >= 2 -> "Import (${session.selectedCount}/${session.items.size})"
                session.items.size == 1 -> "Import"
                else -> "Import to Vault"
              },
            )
          },
          actions = {
            if (session.items.isNotEmpty()) {
              Box {
                TactileIconButton(onClick = { showAddMenu = true }) {
                  Icon(Icons.Default.Add, contentDescription = "Add more images")
                }
                DropdownMenu(
                  expanded = showAddMenu,
                  onDismissRequest = { showAddMenu = false },
                ) {
                  DropdownMenuItem(
                    text = { Text("Add from Photos") },
                    leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                    onClick = {
                      showAddMenu = false
                      launchPhotoPicker()
                    },
                  )
                  DropdownMenuItem(
                    text = { Text("Add Raw Files") },
                    leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                    onClick = {
                      showAddMenu = false
                      launchRawFilePicker()
                    },
                  )
                }
              }
            }
          },
        )
      },
      bottomBar = {
        if (session.items.isNotEmpty()) {
          Surface(
            tonalElevation = 3.dp,
            color = MaterialTheme.colorScheme.surface,
          ) {
            val buttonLabel = when {
              isSaving -> "Saving..."
              savePlan.actionableCount == 0 && savePlan.downloadingSelectedCount > 0 ->
                "Waiting for ${savePlan.downloadingSelectedCount} download${if (savePlan.downloadingSelectedCount == 1) "" else "s"}..."
              savePlan.newCount > 0 && savePlan.mergeCount > 0 ->
                "Save ${savePlan.newCount} new, merge ${savePlan.mergeCount}"
              savePlan.mergeCount > 0 ->
                if (savePlan.mergeCount == 1) "Merge into Vault" else "Merge ${savePlan.mergeCount} into Vault"
              savePlan.newCount == 1 -> "Save to Vault"
              savePlan.newCount > 1 -> "Save ${savePlan.newCount} Images to Vault"
              else -> "Select an image to save"
            }

            TactileButton(
              onClick = {
                if (savePlan.actionableCount == 0 || isSaving || isStaging) return@TactileButton
                val pendingTagRaw = tagInput
                val pendingSourceRaw = sourceInput
                tagInput = ""
                sourceInput = ""
                scope.launch {
                  isSaving = true
                  errorBanner = null
                  try {
                    val extraDrafts = resolveDraftTags(
                      parseTagInputs(pendingTagRaw),
                      TagProvenance.Manual,
                    )
                    val requests = buildBatchImportRequests(
                      state = session,
                      extraDraftTagsInCurrentScope = extraDrafts,
                      extraSourceInCurrentScope = pendingSourceRaw,
                    )
                    val result = repository.importBatch(requests)
                    onSaved(result, launchedFromShare)
                  } catch (e: Exception) {
                    errorBanner = "Failed to save: ${e.message ?: e::class.java.simpleName}"
                  } finally {
                    isSaving = false
                  }
                }
              },
              enabled = savePlan.actionableCount > 0 && !isSaving && !isStaging,
              modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
              if (isSaving) {
                CircularProgressIndicator(
                  modifier = Modifier.size(18.dp),
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text(buttonLabel)
              } else {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(buttonLabel)
              }
            }
          }
        }
      },
    ) { innerPadding ->
      Column(
        modifier = Modifier
          .fillMaxSize()
          .padding(top = innerPadding.calculateTopPadding())
          .imePadding()
          .verticalScroll(rememberScrollState())
          .padding(
            start = 16.dp,
            top = 8.dp,
            end = 16.dp,
            bottom = innerPadding.calculateBottomPadding() + 16.dp,
          ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        statusBanner?.let { msg ->
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              if (isFetchingRemote || isStaging) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
              } else {
                Icon(
                  Icons.Default.CheckCircle,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                  modifier = Modifier.size(18.dp),
                )
              }
              Spacer(Modifier.width(10.dp))
              Text(msg, style = MaterialTheme.typography.bodySmall)
            }
          }
        }

        errorBanner?.let { err ->
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
              )
              Spacer(Modifier.width(10.dp))
              Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }

        // Layout A: Empty Entry State
        if (session.items.isEmpty()) {
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Choose images", style = MaterialTheme.typography.titleSmall)
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              TactileOutlinedButton(
                onClick = ::launchPhotoPicker,
                modifier = Modifier.weight(1f),
              ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Photos")
              }
              TactileOutlinedButton(
                onClick = ::launchRawFilePicker,
                modifier = Modifier.weight(1f),
              ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Raw Files")
              }
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

          SourcesEditorSection(
            sources = scopeSources,
            inputText = sourceInput,
            onInputChange = { sourceInput = it },
            onAddSource = { commitSourceInput() },
            onRemoveSource = { url -> session = removeSourceFromScope(session, url) },
            canFetchRemote = activeExtractableCandidate != null,
            fetchProviderLabel = fetchProviderLabel,
            isFetchingRemote = isFetchingRemote,
            onFetchRemote = {
              val target = commitSourceInput() ?: activeExtractableCandidate
              if (target != null) {
                scope.launch { runRemoteExtraction(target) }
              }
            },
          )

          Text(
            text = "Supported extractors: ${sourceExtractors.extractors.joinToString(", ") { it.displayName }}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          if (activeTagger == null && showAutoTagBanner) {
            AutoTagSetupBanner(
              onOpenSettings = onOpenAutoTagSettings,
              onDismiss = { showAutoTagBanner = false },
            )
          }
        } else {
          // Layout B (Single-Image Fast Path) & Layout C (Multi-Image Batch Path)
          if (session.items.size == 1) {
            val only = session.items.first()
            ImportHeroPreviewCard(
              item = only,
              indexLabel = null,
              showIncludeToggle = false,
              maxPreviewHeight = maxPreviewHeight,
              onToggleSelected = { session = toggleItemSelected(session, only.id) },
              onRemove = { session = removeItem(session, only.id) },
              onRetryDownload = {
                val failed = only.media as? StagedMediaState.Failed ?: return@ImportHeroPreviewCard
                session = markSlotDownloading(session, only.id)
                launchSlotDownload(only.id, failed.candidate, failed.extractorId, failed.backendName)
              },
              onInspectFullscreen = { fullscreenFile = it },
            )
          } else {
            val pagerState = rememberPagerState(
              initialPage = session.clampedActiveIndex,
              pageCount = { session.items.size },
            )
            LaunchedEffect(pagerState) {
              snapshotFlow { pagerState.currentPage }
                .distinctUntilChanged()
                .collect { page ->
                  if (page != session.activeItemIndex && page in session.items.indices) {
                    session = session.copy(activeItemIndex = page)
                  }
                }
            }
            LaunchedEffect(session.clampedActiveIndex, session.items.size) {
              val target = session.clampedActiveIndex
              if (target in session.items.indices && pagerState.currentPage != target) {
                pagerState.animateScrollToPage(target)
              }
            }

            HorizontalPager(
              state = pagerState,
              pageSpacing = 10.dp,
              modifier = Modifier.fillMaxWidth(),
            ) { page ->
              val item = session.items[page]
              ImportHeroPreviewCard(
                item = item,
                indexLabel = "${page + 1}/${session.items.size}",
                showIncludeToggle = true,
                maxPreviewHeight = maxPreviewHeight,
                onToggleSelected = { session = toggleItemSelected(session, item.id) },
                onRemove = { session = removeItem(session, item.id) },
                onRetryDownload = {
                  val failed = item.media as? StagedMediaState.Failed ?: return@ImportHeroPreviewCard
                  session = markSlotDownloading(session, item.id)
                  launchSlotDownload(item.id, failed.candidate, failed.extractorId, failed.backendName)
                },
                onInspectFullscreen = { fullscreenFile = it },
              )
            }

            ImportFilmstripBar(
              items = session.items,
              activeIndex = session.clampedActiveIndex,
              onSelectActive = { idx -> session = session.copy(activeItemIndex = idx) },
              onToggleSelected = { id -> session = toggleItemSelected(session, id) },
              onSelectAll = { session = selectAllItems(session) },
              onSelectOnlyActive = {
                session.activeItem?.let { current ->
                  session = selectOnlyItem(session, current.id)
                }
              },
              onAddMore = { showAddMenu = true },
            )

            // Scope switcher: This image (#N) | All selected (K)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
              TactileSegmentedButton(
                selected = session.batchScope == ImportEditScope.PER_IMAGE,
                onClick = { session = session.copy(batchScope = ImportEditScope.PER_IMAGE) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
              ) {
                Text("This image (#${session.clampedActiveIndex + 1})", style = MaterialTheme.typography.labelMedium)
              }
              TactileSegmentedButton(
                selected = session.batchScope == ImportEditScope.ALL_SELECTED,
                onClick = { session = session.copy(batchScope = ImportEditScope.ALL_SELECTED) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
              ) {
                Text("All selected (${session.selectedCount})", style = MaterialTheme.typography.labelMedium)
              }
            }
          }

          // Per-image duplicate & alt-text cards (shown in SINGLE and PER_IMAGE scopes)
          if (activeScope != ImportEditScope.ALL_SELECTED && activeItem != null) {
            activeItem.duplicate?.let { dup ->
              DuplicateResolutionCard(
                duplicate = dup,
                action = activeItem.duplicateAction,
                repository = repository,
                onSelectAction = { action ->
                  session = setDuplicateAction(session, activeItem.id, action)
                },
                onOpenDiff = { showDuplicateDiffForItemId = activeItem.id },
              )
            }

            activeItem.altText?.let { alt ->
              AltTextBanner(
                altText = alt,
                alreadyInNote = alt in scopeNote,
                onAddToNote = { session = appendAltTextToActiveNote(session) },
              )
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

          DraftTagEditorSection(
            title = tagSectionTitle,
            inheritedSharedTags = scopeInheritedTags,
            localTags = scopeLocalTags,
            inputText = tagInput,
            suggestions = tagSuggestions,
            onInputChange = { next ->
              if (next.endsWith(" ") && !next.trimEnd().endsWith(":")) {
                commitTagInput(next)
              } else {
                tagInput = next
              }
            },
            onCommitInput = { commitTagInput() },
            onSelectSuggestion = { chosen ->
              tagInput = ""
              tagSuggestions = emptyList()
              session = addTagsToScope(session, listOf(DraftTag.Existing(chosen, TagProvenance.Manual)))
            },
            onRemoveTagKey = { key -> session = removeTagFromScope(session, key) },
          )

          // Auto-tag suggestions tray sits BELOW the tag input so async results & expand/collapse
          // never shift the tag textbox vertically while typing.
          if (activeScope != ImportEditScope.ALL_SELECTED && activeItem != null) {
            val itemJobState = when {
              activeTagger == null -> AutoTagJobState.Unavailable
              activeItem.readyMedia == null -> AutoTagJobState.Idle
              else -> activeItem.autoTagState
            }
            val itemThreshold = activeItem.autoTagThresholdOverride ?: autoTagSettings.suggestThreshold
            val existingKeys = remember(activeItem, session.shared) {
              effectiveTagsFor(activeItem, session.shared).mapTo(HashSet()) { it.stableKey }
            }
            val resolvedSuggestions = remember(
              itemJobState,
              autoTagSettings,
              vaultLookup,
              itemThreshold,
              activeItem.autoTagVaultOnly,
              existingKeys,
              activeItem.dismissedSuggestionKeys,
            ) {
              val readyPred = (itemJobState as? AutoTagJobState.Ready)?.predictionSet
              if (readyPred == null) {
                emptyList()
              } else {
                resolveAutoTagSuggestions(
                  predictionSet = readyPred,
                  settings = autoTagSettings,
                  vaultLookup = vaultLookup,
                  threshold = itemThreshold,
                  vaultOnly = activeItem.autoTagVaultOnly,
                  excludedTagKeys = existingKeys,
                  dismissedKeys = activeItem.dismissedSuggestionKeys,
                )
              }
            }

            if (activeTagger != null || showAutoTagBanner) {
              val activeRuntimeStatus = activeTagger?.runtimeStatus?.collectAsState()?.value
              val idleDisabledMessage = when (activeItem.media) {
                is StagedMediaState.Downloading -> "Waiting for image to load..."
                is StagedMediaState.Failed -> "Image unavailable for auto-tagging"
                is StagedMediaState.Ready -> null
              }
              AutoTagSuggestionsTray(
                jobState = itemJobState,
                modelShortName = activeTagger?.shortName,
                runtimeStatus = activeRuntimeStatus,
                suggestions = resolvedSuggestions,
                threshold = itemThreshold,
                vaultOnly = activeItem.autoTagVaultOnly,
                repository = repository,
                idleDisabledMessage = idleDisabledMessage,
                idleDisabledShowProgress = activeItem.media is StagedMediaState.Downloading,
                onThresholdChange = { next ->
                  session = updateItemAutoTag(session, activeItem.id) {
                    it.copy(autoTagThresholdOverride = next)
                  }
                },
                onVaultOnlyChange = { next ->
                  session = updateItemAutoTag(session, activeItem.id) {
                    it.copy(autoTagVaultOnly = next)
                  }
                },
                onRunAutoTag = { force ->
                  triggerAutoTagForItem(activeItem, priority = 0, forceRefresh = force)
                },
                onAcceptSuggestion = { suggestion ->
                  val modelId = activeTagger?.modelId ?: return@AutoTagSuggestionsTray
                  session = addTagsToSpecificItem(session, activeItem.id, listOf(suggestion.toDraftTag(modelId)))
                },
                onAcceptWithNamespace = { suggestion, ns ->
                  val modelId = activeTagger?.modelId ?: return@AutoTagSuggestionsTray
                  session = addTagsToSpecificItem(
                    session,
                    activeItem.id,
                    listOf(suggestion.toDraftTag(modelId, namespaceOverride = ns)),
                  )
                },
                onAcceptMappedTag = { suggestion, existingTag ->
                  val modelId = activeTagger?.modelId ?: return@AutoTagSuggestionsTray
                  val draft = DraftTag.Existing(
                    entity = existingTag,
                    provenance = TagProvenance.AutoTagger(modelId, suggestion.confidence),
                  )
                  session = addTagsToSpecificItem(session, activeItem.id, listOf(draft))
                  session = updateItemAutoTag(session, activeItem.id) {
                    it.copy(dismissedSuggestionKeys = it.dismissedSuggestionKeys + suggestion.stableKey)
                  }
                },
                onAcceptMany = { list ->
                  val modelId = activeTagger?.modelId ?: return@AutoTagSuggestionsTray
                  session = addTagsToSpecificItem(session, activeItem.id, list.map { it.toDraftTag(modelId) })
                },
                onDismissSuggestion = { suggestion ->
                  session = updateItemAutoTag(session, activeItem.id) {
                    it.copy(dismissedSuggestionKeys = it.dismissedSuggestionKeys + suggestion.stableKey)
                  }
                },
                onBlockTag = { rawName -> autoTagManager.preferences.blockTag(rawName) },
                onOpenSetup = onOpenAutoTagSettings,
              )
            }
          } else if (activeScope == ImportEditScope.ALL_SELECTED && activeTagger != null) {
            val selectedItems = session.items.filter { it.selected && it.readyMedia != null }
            val downloadingSelectedCount = session.items.count { it.selected && it.media is StagedMediaState.Downloading }
            val readyItems = selectedItems.filter {
              (it.autoTagState as? AutoTagJobState.Ready)?.predictionSet?.modelId == activeTagger.modelId
            }
            val highCutoff = maxOf(autoTagSettings.suggestThreshold, 0.80f)
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
              border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = "Batch Auto-Tag · ${activeTagger.shortName}",
                    style = MaterialTheme.typography.labelMedium,
                  )
                  Text(
                    text = if (selectedItems.isEmpty() && downloadingSelectedCount > 0) {
                      "Waiting for $downloadingSelectedCount image${if (downloadingSelectedCount == 1) "" else "s"} to load..."
                    } else {
                      "${readyItems.size}/${selectedItems.size} selected tagged"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                if (readyItems.size < selectedItems.size) {
                  TactileTextButton(
                    onClick = {
                      selectedItems.forEachIndexed { idx, it ->
                        triggerAutoTagForItem(it, priority = 10 + idx, forceRefresh = false)
                      }
                    },
                  ) {
                    Text("Tag all", style = MaterialTheme.typography.labelSmall)
                  }
                }
                if (readyItems.isNotEmpty()) {
                  TactileTextButton(
                    onClick = {
                      var updated = session
                      for (item in readyItems) {
                        val pred = (item.autoTagState as? AutoTagJobState.Ready)?.predictionSet ?: continue
                        val existing = effectiveTagsFor(item, updated.shared).mapTo(HashSet()) { it.stableKey }
                        val toAdd = resolveAutoTagSuggestions(
                          predictionSet = pred,
                          settings = autoTagSettings,
                          vaultLookup = vaultLookup,
                          threshold = highCutoff,
                          excludedTagKeys = existing,
                          dismissedKeys = item.dismissedSuggestionKeys,
                        ).map { it.toDraftTag(pred.modelId) }
                        updated = addTagsToSpecificItem(updated, item.id, toAdd)
                      }
                      session = updated
                    },
                  ) {
                    Text("Accept ≥80% all", style = MaterialTheme.typography.labelSmall)
                  }
                }
              }
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

          SourcesEditorSection(
            sources = scopeSources,
            inputText = sourceInput,
            onInputChange = { sourceInput = it },
            onAddSource = { commitSourceInput() },
            onRemoveSource = { url -> session = removeSourceFromScope(session, url) },
            canFetchRemote = activeExtractableCandidate != null,
            fetchProviderLabel = fetchProviderLabel,
            isFetchingRemote = isFetchingRemote,
            onFetchRemote = {
              val target = commitSourceInput() ?: activeExtractableCandidate
              if (target != null) {
                scope.launch { runRemoteExtraction(target) }
              }
            },
          )

          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

          Column {
            Text(noteSectionTitle, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
              value = scopeNote,
              onValueChange = { session = updateNoteInScope(session, it) },
              modifier = Modifier.fillMaxWidth(),
              minLines = 2,
              maxLines = 5,
              placeholder = {
                Text(
                  if (activeScope == ImportEditScope.ALL_SELECTED) {
                    "Shared caption or notes for all selected images..."
                  } else {
                    "Caption, alt text, or personal notes..."
                  },
                )
              },
            )
          }
        }

        Spacer(Modifier.height(16.dp))
      }
    }

    // Fullscreen staged image inspection overlay
    fullscreenFile?.let { file ->
      FullscreenZoomableImage(
        file = file,
        onExit = { fullscreenFile = null },
      )
    }

    // Duplicate diff comparison dialog
    showDuplicateDiffForItemId?.let { targetId ->
      val item = session.items.firstOrNull { it.id == targetId }
      val dup = item?.duplicate
      if (item != null && dup != null) {
        DuplicateDiffDialog(
          duplicate = dup,
          incomingTags = effectiveTagsFor(item, session.shared),
          incomingSources = effectiveSourcesFor(item, session.shared),
          incomingNote = effectiveNoteFor(item, session.shared),
          onDismiss = { showDuplicateDiffForItemId = null },
        )
      } else {
        showDuplicateDiffForItemId = null
      }
    }

    // Unsaved work discard confirmation dialog (Priority 1 Back Ownership)
    if (showDiscardDialog) {
      AlertDialog(
        onDismissRequest = { showDiscardDialog = false },
        title = { Text("Discard import?") },
        text = {
          val msg = if (session.items.isNotEmpty()) {
            val noun = if (session.items.size == 1) "staged image" else "staged images"
            "You have ${session.items.size} $noun that have not been saved to your vault."
          } else {
            "Your draft tags, sources, or notes have not been saved."
          }
          Text(msg)
        },
        confirmButton = {
          TactileTextButton(
            onClick = {
              showDiscardDialog = false
              onBack()
            },
          ) {
            Text("Discard", color = MaterialTheme.colorScheme.error)
          }
        },
        dismissButton = {
          TactileTextButton(onClick = { showDiscardDialog = false }) {
            Text("Keep editing")
          }
        },
      )
    }
  }
}
