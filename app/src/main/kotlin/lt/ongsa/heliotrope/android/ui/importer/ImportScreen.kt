package lt.ongsa.heliotrope.android.ui.importer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.remote.ExtractionStatus
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.extractUrlsFromText
import lt.ongsa.heliotrope.android.domain.util.mimeForExtension
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.domain.util.suggestArtistTagFromUrl
import lt.ongsa.heliotrope.android.ui.components.SourcesEditorSection
import lt.ongsa.heliotrope.android.ui.components.TagEditorSection
import lt.ongsa.heliotrope.android.ui.components.formatByteSize
import lt.ongsa.heliotrope.android.ui.theme.TagMetaColor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
  sessionId: Long,
  repository: VaultRepository,
  sourceExtractors: SourceExtractorRegistry,
  initialShare: IncomingSharePayload?,
  onBack: () -> Unit,
  onSaved: (List<String>) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val stagingDir = remember(sessionId) {
    File(context.cacheDir, "import_staging/$sessionId")
  }

  var stagedImages by remember(sessionId) { mutableStateOf<List<StagedImage>>(emptyList()) }
  var tags by remember(sessionId) { mutableStateOf<List<TagEntity>>(emptyList()) }
  var tagInput by remember(sessionId) { mutableStateOf("") }
  var tagSuggestions by remember(sessionId) { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var sources by remember(sessionId) { mutableStateOf<List<String>>(emptyList()) }
  var sourceInput by remember(sessionId) { mutableStateOf("") }
  var note by remember(sessionId) { mutableStateOf("") }

  var isStaging by remember(sessionId) { mutableStateOf(false) }
  var isFetchingRemote by remember(sessionId) { mutableStateOf(false) }
  var isSaving by remember(sessionId) { mutableStateOf(false) }
  var statusBanner by remember(sessionId) { mutableStateOf<String?>(null) }
  var errorBanner by remember(sessionId) { mutableStateOf<String?>(null) }

  DisposableEffect(stagingDir) {
    onDispose { stagingDir.deleteRecursively() }
  }

  fun appendStagedUnique(incoming: List<StagedImage>) {
    val existingShas = stagedImages.map { it.sha256 }.toHashSet()
    val fresh = incoming.filter { existingShas.add(it.sha256) }
    if (fresh.isNotEmpty()) stagedImages = stagedImages + fresh
  }

  suspend fun resolveAndAppendTags(inputs: List<ParsedTagInput>) {
    if (inputs.isEmpty()) return
    val resolved = inputs.map { repository.resolveOrCreateTag(it) }
    tags = (tags + resolved).distinctBy { it.id }
  }

  suspend fun runRemoteExtraction(inputUrl: String) {
    isFetchingRemote = true
    errorBanner = null
    statusBanner = "Extracting images via ${sourceExtractors.findExtractor(inputUrl)?.displayName ?: "provider"}..."
    try {
      val result = sourceExtractors.extract(inputUrl)
      if (result == null) {
        errorBanner = "No remote extractor supports this URL — pick the image manually below."
        statusBanner = null
        return
      }

      if (result.canonicalSources.isNotEmpty()) {
        sources = (sources + result.canonicalSources).distinct()
      }
      if (result.suggestedTags.isNotEmpty()) {
        resolveAndAppendTags(result.suggestedTags)
      }
      if (note.isBlank() && !result.note.isNullOrBlank()) {
        note = result.note
      }

      when (result.status) {
        ExtractionStatus.OK -> {
          statusBanner = "Downloading ${result.images.size} image(s) from ${result.backendName}..."
          val downloaded = coroutineScope {
            result.images.map { candidate ->
              async {
                val tmp = File(stagingDir, "remote_${nextUlid()}_${candidate.index}.${candidate.ext}")
                val dl = sourceExtractors.downloadImage(candidate, tmp)
                val file = dl.getOrNull() ?: return@async null
                stageFileInPlace(
                  file = file,
                  mimeTypeHint = mimeForExtension(candidate.ext),
                  originalFilename = "${result.extractorId}_${candidate.index}.${candidate.ext}",
                  originLabel = "${result.backendName} #${candidate.index + 1}",
                  alreadyInVaultCheck = { sha -> repository.hasActivePost(sha) },
                )
              }
            }.awaitAll().filterNotNull()
          }
          if (downloaded.isNotEmpty()) {
            appendStagedUnique(downloaded)
            statusBanner = buildString {
              append("Fetched ${downloaded.size} full-res image(s) via ${result.backendName}.")
              if (result.hasUnsupportedMedia) append(" (Video/GIF attachments skipped.)")
            }
          } else {
            statusBanner = null
            errorBanner = "Metadata found via ${result.backendName}, but downloading image bytes failed. Pick the image manually below."
          }
        }

        ExtractionStatus.NEEDS_AUTH -> {
          statusBanner = null
          errorBanner = "This post requires authentication (NSFW/age-gated or protected). Source URL and artist tag are pre-filled — pick the saved image manually below."
        }

        ExtractionStatus.NO_IMAGES -> {
          statusBanner = null
          errorBanner = if (result.hasUnsupportedMedia) {
            "This post only contains video/GIF (no static images)."
          } else {
            "No images found in this post."
          }
        }

        else -> {
          statusBanner = null
          errorBanner = "Remote fetch failed (${result.error ?: result.status}). Source URL is pre-filled — pick the image manually below."
        }
      }
    } finally {
      isFetchingRemote = false
    }
  }

  LaunchedEffect(sessionId) {
    val payload = initialShare ?: return@LaunchedEffect

    if (payload.imageUris.isNotEmpty()) {
      isStaging = true
      val staged = payload.imageUris.mapNotNull { uri ->
        stageContentUriToTempFile(
          context = context,
          uri = uri,
          stagingDir = stagingDir,
          alreadyInVaultCheck = { sha -> repository.hasActivePost(sha) },
        )
      }
      appendStagedUnique(staged)
      isStaging = false
    }

    val sharedText = payload.sharedText
    if (!sharedText.isNullOrBlank()) {
      val urls = extractUrlsFromText(sharedText)
      if (urls.isNotEmpty()) {
        sources = (sources + urls).distinct()
        resolveAndAppendTags(urls.mapNotNull(::suggestArtistTagFromUrl))
        val extractable = urls.firstOrNull { sourceExtractors.canExtract(it) }
        if (extractable != null) {
          runRemoteExtraction(extractable)
        } else {
          statusBanner = "Shared URL added. Pick an image below to attach."
        }
      } else {
        note = sharedText
      }
    }
  }

  LaunchedEffect(tagInput, tags) {
    val currentToken = tagInput.substringAfterLast(' ').trim()
    val chosenIds = tags.map { it.id }.toSet()
    tagSuggestions = if (currentToken.isNotEmpty()) {
      repository.suggestTags(currentToken, limit = 12).filter { it.tag.id !in chosenIds }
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
      val staged = uris.mapNotNull { uri ->
        stageContentUriToTempFile(
          context = context,
          uri = uri,
          stagingDir = stagingDir,
          alreadyInVaultCheck = { sha -> repository.hasActivePost(sha) },
        )
      }
      appendStagedUnique(staged)
      isStaging = false
    }
  }

  val rawFilePickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.OpenMultipleDocuments(),
  ) { uris ->
    if (uris.isEmpty()) return@rememberLauncherForActivityResult
    scope.launch {
      isStaging = true
      val staged = uris.mapNotNull { uri ->
        stageContentUriToTempFile(
          context = context,
          uri = uri,
          stagingDir = stagingDir,
          alreadyInVaultCheck = { sha -> repository.hasActivePost(sha) },
        )
      }
      appendStagedUnique(staged)
      isStaging = false
    }
  }

  fun commitTagInput(raw: String = tagInput) {
    val parsed = parseTagInputs(raw)
    if (parsed.isEmpty()) return
    tagInput = ""
    scope.launch { resolveAndAppendTags(parsed) }
  }

  fun commitSourceInput(): String? {
    val clean = normalizeUrl(sourceInput)
    if (clean.isEmpty()) return null
    sources = (sources + clean).distinct()
    suggestArtistTagFromUrl(clean)?.let { suggested ->
      scope.launch { resolveAndAppendTags(listOf(suggested)) }
    }
    sourceInput = ""
    return clean
  }

  val activeExtractableCandidate = remember(sourceInput, sources) {
    val fromInput = sourceInput.trim().takeIf { sourceExtractors.canExtract(it) }
    fromInput ?: sources.firstOrNull { sourceExtractors.canExtract(it) }
  }
  val fetchProviderLabel = remember(activeExtractableCandidate) {
    activeExtractableCandidate?.let { sourceExtractors.findExtractor(it)?.displayName }
  }

  val selectedCount = stagedImages.count { it.selected }

  Scaffold(
    topBar = {
      TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.background,
        ),
        navigationIcon = {
          IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        title = { Text("Import to Vault") },
      )
    },
    bottomBar = {
      Surface(
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.surface,
      ) {
        Button(
          onClick = {
            val chosen = stagedImages.filter { it.selected }
            if (chosen.isEmpty()) return@Button
            val pendingTagText = tagInput
            tagInput = ""
            commitSourceInput()
            scope.launch {
              isSaving = true
              errorBanner = null
              try {
                val extraTags = parseTagInputs(pendingTagText).map { repository.resolveOrCreateTag(it) }
                val finalTags = (tags + extraTags).distinctBy { it.id }
                tags = finalTags
                val savedShas = chosen.map { img ->
                  repository.importFile(
                    sourceFile = img.localFile,
                    mimeTypeHint = img.mimeType,
                    originalFilename = img.originalFilename,
                    dimensionsHint = ImageDimensions(img.width, img.height),
                    tags = finalTags,
                    sources = sources,
                    note = note,
                  ).sha256
                }
                onSaved(savedShas)
              } catch (e: Exception) {
                errorBanner = "Failed to save: ${e.message ?: e::class.java.simpleName}"
              } finally {
                isSaving = false
              }
            }
          },
          enabled = selectedCount > 0 && !isSaving && !isStaging,
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
          if (isSaving) {
            CircularProgressIndicator(
              modifier = Modifier.size(18.dp),
              strokeWidth = 2.dp,
              color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(Modifier.width(8.dp))
            Text("Saving...")
          } else {
            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
              if (selectedCount <= 1) "Save to Vault" else "Save $selectedCount Images to Vault",
            )
          }
        }
      }
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .imePadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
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

      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Images", style = MaterialTheme.typography.titleSmall)
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = {
              photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
              )
            },
            modifier = Modifier.weight(1f),
          ) {
            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Photos")
          }
          OutlinedButton(
            onClick = { rawFilePickerLauncher.launch(arrayOf("image/*")) },
            modifier = Modifier.weight(1f),
          ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Raw Files")
          }
        }

        if (stagedImages.isNotEmpty()) {
          LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
          ) {
            items(stagedImages, key = { it.id }) { img ->
              StagedImageCard(
                image = img,
                onToggleSelect = {
                  stagedImages = stagedImages.map {
                    if (it.id == img.id) it.copy(selected = !it.selected) else it
                  }
                },
                onRemove = { stagedImages = stagedImages.filterNot { it.id == img.id } },
              )
            }
          }
        }
      }

      SourcesEditorSection(
        sources = sources,
        inputText = sourceInput,
        onInputChange = { sourceInput = it },
        onAddSource = { commitSourceInput() },
        onRemoveSource = { url -> sources = sources - url },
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

      TagEditorSection(
        tags = tags,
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
          tags = (tags + chosen).distinctBy { it.id }
        },
        onRemoveTag = { t -> tags = tags.filterNot { it.id == t.id } },
      )

      Column {
        Text("Note (optional)", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
          value = note,
          onValueChange = { note = it },
          modifier = Modifier.fillMaxWidth(),
          minLines = 2,
          maxLines = 5,
          placeholder = { Text("Caption, alt text, or personal notes...") },
        )
      }

      Spacer(Modifier.height(16.dp))
    }
  }
}

@Composable
private fun StagedImageCard(
  image: StagedImage,
  onToggleSelect: () -> Unit,
  onRemove: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.surfaceVariant,
    border = BorderStroke(
      width = if (image.selected) 2.dp else 1.dp,
      color = if (image.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
    ),
    modifier = Modifier
      .width(156.dp)
      .clickable(onClick = onToggleSelect),
  ) {
    Column {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(156.dp)
          .background(Color.Black),
      ) {
        AsyncImage(
          model = image.localFile,
          contentDescription = image.originalFilename,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
        Checkbox(
          checked = image.selected,
          onCheckedChange = { onToggleSelect() },
          modifier = Modifier.align(Alignment.TopStart),
        )
        IconButton(
          onClick = onRemove,
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(2.dp)
            .size(28.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color.Black.copy(alpha = 0.6f)),
        ) {
          Icon(
            Icons.Default.Close,
            contentDescription = "Remove",
            tint = Color.White,
            modifier = Modifier.size(16.dp),
          )
        }
        if (image.alreadyInVault) {
          Surface(
            color = TagMetaColor.copy(alpha = 0.92f),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier
              .align(Alignment.BottomStart)
              .padding(6.dp),
          ) {
            Text(
              text = "IN VAULT (MERGE)",
              style = MaterialTheme.typography.labelSmall,
              color = Color.Black,
              modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            )
          }
        }
      }

      Column(modifier = Modifier.padding(8.dp)) {
        Text(
          text = "${image.width}×${image.height} · ${image.ext.uppercase()}",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "${formatByteSize(image.fileSize)} · ${image.sha256.take(8)}",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
