package lt.ongsa.heliotrope.android.ui.detail

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import java.io.File
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.ui.components.BooruTagChip
import lt.ongsa.heliotrope.android.ui.components.SourcesEditorSection
import lt.ongsa.heliotrope.android.ui.components.TagEditorSection
import lt.ongsa.heliotrope.android.ui.components.formatByteSize
import lt.ongsa.heliotrope.android.ui.components.formatTimestamp
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PostDetailScreen(
  sha256: String,
  repository: VaultRepository,
  onBack: () -> Unit,
  onTagClick: (TagEntity) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val revision by repository.revision.collectAsState()

  var post by remember(sha256) { mutableStateOf<PostDetail?>(null) }
  var isEditing by remember(sha256) { mutableStateOf(false) }
  var isFullscreen by remember(sha256) { mutableStateOf(false) }
  var showDeleteDialog by remember(sha256) { mutableStateOf(false) }

  // Edit buffers
  var editTags by remember(sha256) { mutableStateOf<List<TagEntity>>(emptyList()) }
  var editTagInput by remember(sha256) { mutableStateOf("") }
  var editTagSuggestions by remember(sha256) { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var editSources by remember(sha256) { mutableStateOf<List<String>>(emptyList()) }
  var editSourceInput by remember(sha256) { mutableStateOf("") }
  var editNote by remember(sha256) { mutableStateOf("") }

  LaunchedEffect(sha256, revision) {
    val loaded = repository.getPostDetail(sha256)
    post = loaded
    if (loaded != null && !isEditing) {
      editTags = loaded.tags
      editSources = loaded.sources
      editNote = loaded.note.orEmpty()
    }
  }

  LaunchedEffect(editTagInput, editTags, isEditing) {
    if (!isEditing) return@LaunchedEffect
    val token = editTagInput.substringAfterLast(' ').trim()
    val chosenIds = editTags.map { it.id }.toSet()
    editTagSuggestions = if (token.isNotEmpty()) {
      repository.suggestTags(token, limit = 12).filter { it.tag.id !in chosenIds }
    } else {
      emptyList()
    }
  }

  val current = post
  if (current == null) {
    Scaffold(
      topBar = {
        TopAppBar(
          navigationIcon = {
            IconButton(onClick = onBack) {
              Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
          },
          title = { Text("Post") },
        )
      },
    ) { pad ->
      Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
        Text("Post not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    return
  }

  val mediaFile = remember(current.sha256, current.extension) {
    repository.mediaFileFor(current.sha256, current.extension)
  }

  if (isFullscreen) {
    FullscreenZoomableImage(
      file = mediaFile,
      onExit = { isFullscreen = false },
    )
    return
  }

  if (showDeleteDialog) {
    AlertDialog(
      onDismissRequest = { showDeleteDialog = false },
      title = { Text("Delete post?") },
      text = {
        Text("This writes a delete tombstone to the op-log and removes the local media file from the vault.")
      },
      confirmButton = {
        TextButton(
          onClick = {
            showDeleteDialog = false
            scope.launch {
              repository.deletePost(current.sha256)
              onBack()
            }
          },
        ) {
          Text("Delete", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { showDeleteDialog = false }) {
          Text("Cancel")
        }
      },
    )
  }

  fun commitEditTags(raw: String = editTagInput) {
    val parsed = parseTagInputs(raw)
    if (parsed.isEmpty()) return
    editTagInput = ""
    scope.launch {
      val resolved = parsed.map { repository.resolveOrCreateTag(it) }
      editTags = (editTags + resolved).distinctBy { it.id }
    }
  }

  fun commitEditSource() {
    val clean = normalizeUrl(editSourceInput)
    if (clean.isNotEmpty()) {
      editSources = (editSources + clean).distinct()
      editSourceInput = ""
    }
  }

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
        title = {
          Text(
            text = current.sha256.take(10),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.titleMedium,
          )
        },
        actions = {
          IconButton(onClick = { isFullscreen = true }) {
            Icon(Icons.Default.Fullscreen, contentDescription = "Fullscreen zoom")
          }
          IconButton(onClick = { shareVaultImage(context, mediaFile, current.mimeType) }) {
            Icon(Icons.Default.Share, contentDescription = "Share image")
          }
          IconButton(
            onClick = {
              if (!isEditing) {
                editTags = current.tags
                editSources = current.sources
                editNote = current.note.orEmpty()
              }
              isEditing = !isEditing
            },
          ) {
            Icon(
              Icons.Default.Edit,
              contentDescription = "Edit metadata",
              tint = if (isEditing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
          }
          IconButton(onClick = { showDeleteDialog = true }) {
            Icon(
              Icons.Default.Delete,
              contentDescription = "Delete post",
              tint = MaterialTheme.colorScheme.error,
            )
          }
        },
      )
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .imePadding()
        .verticalScroll(rememberScrollState()),
    ) {
      // Image preview banner (tap to open pinch-to-zoom fullscreen viewer)
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(360.dp)
          .background(Color.Black)
          .clickable { isFullscreen = true },
        contentAlignment = Alignment.Center,
      ) {
        AsyncImage(
          model = mediaFile,
          contentDescription = null,
          contentScale = ContentScale.Fit,
          modifier = Modifier.fillMaxSize(),
        )
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        if (isEditing) {
          TagEditorSection(
            tags = editTags,
            inputText = editTagInput,
            suggestions = editTagSuggestions,
            onInputChange = { next ->
              if (next.endsWith(" ") && !next.trimEnd().endsWith(":")) {
                commitEditTags(next)
              } else {
                editTagInput = next
              }
            },
            onCommitInput = { commitEditTags() },
            onSelectSuggestion = { t ->
              editTagInput = ""
              editTagSuggestions = emptyList()
              editTags = (editTags + t).distinctBy { it.id }
            },
            onRemoveTag = { t -> editTags = editTags.filterNot { it.id == t.id } },
          )

          SourcesEditorSection(
            sources = editSources,
            inputText = editSourceInput,
            onInputChange = { editSourceInput = it },
            onAddSource = { commitEditSource() },
            onRemoveSource = { s -> editSources = editSources - s },
          )

          Column {
            Text("Note", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
              value = editNote,
              onValueChange = { editNote = it },
              modifier = Modifier.fillMaxWidth(),
              minLines = 2,
              maxLines = 6,
            )
          }

          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
              onClick = { isEditing = false },
              modifier = Modifier.weight(1f),
            ) {
              Text("Cancel")
            }
            Button(
              onClick = {
                val pendingTagText = editTagInput
                editTagInput = ""
                commitEditSource()
                scope.launch {
                  val extra = parseTagInputs(pendingTagText).map { repository.resolveOrCreateTag(it) }
                  val finalTags = (editTags + extra).distinctBy { it.id }
                  editTags = finalTags
                  repository.updatePostMetadata(
                    sha256 = current.sha256,
                    newTags = finalTags,
                    newSources = editSources,
                    newNote = editNote,
                  )
                  isEditing = false
                }
              },
              modifier = Modifier.weight(1f),
            ) {
              Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(Modifier.width(6.dp))
              Text("Save")
            }
          }
        } else {
          // Tags grouped by namespace
          Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Tags", style = MaterialTheme.typography.titleSmall)
            if (current.tags.isEmpty()) {
              Text(
                text = "No tags yet. Tap Edit to add tags.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              val grouped = current.tags.groupBy { it.namespace }
              for (ns in TagNamespace.entries) {
                val nsTags = grouped[ns].orEmpty()
                if (nsTags.isEmpty()) continue
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Text(
                    text = ns.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tagAccentColor(ns),
                  )
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                  ) {
                    nsTags.sorted().forEach { tag ->
                      BooruTagChip(tag = tag, onClick = { onTagClick(tag) })
                    }
                  }
                }
              }
            }
          }

          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

          // Multiple source URLs
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Sources", style = MaterialTheme.typography.titleSmall)
            if (current.sources.isEmpty()) {
              Text(
                text = "No source URLs",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            } else {
              current.sources.forEach { url ->
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = MaterialTheme.colorScheme.surfaceVariant,
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .clickable { openUrlInBrowser(context, url) }
                      .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Icon(
                      Icons.Default.OpenInBrowser,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.secondary,
                      modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                      text = url,
                      style = MaterialTheme.typography.bodySmall,
                      fontFamily = FontFamily.Monospace,
                      color = MaterialTheme.colorScheme.secondary,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f),
                    )
                    IconButton(
                      onClick = { copyToClipboard(context, "Source URL", url) },
                      modifier = Modifier.size(28.dp),
                    ) {
                      Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = "Copy URL",
                        modifier = Modifier.size(16.dp),
                      )
                    }
                  }
                }
              }
            }
          }

          // Optional Note
          if (!current.note.isNullOrBlank()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text("Note", style = MaterialTheme.typography.titleSmall)
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
              ) {
                Text(
                  text = current.note,
                  style = MaterialTheme.typography.bodyMedium,
                  modifier = Modifier.padding(12.dp),
                )
              }
            }
          }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

        // Technical metadata
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("Technical Metadata", style = MaterialTheme.typography.titleSmall)
          Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
              ) {
                MetaLine("SHA-256", current.sha256, modifier = Modifier.weight(1f))
                IconButton(
                  onClick = { copyToClipboard(context, "SHA-256", current.sha256) },
                  modifier = Modifier.size(28.dp),
                ) {
                  Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = "Copy SHA-256",
                    modifier = Modifier.size(16.dp),
                  )
                }
              }
              MetaLine("Dimensions", "${current.width} × ${current.height}")
              MetaLine("File Size", formatByteSize(current.fileSize))
              MetaLine("MIME / Ext", "${current.mimeType} (.${current.extension})")
              current.originalFilename?.let { MetaLine("Original Name", it) }
              MetaLine("Added", formatTimestamp(current.createdAt))
              MetaLine("Updated", formatTimestamp(current.updatedAt))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun FullscreenZoomableImage(
  file: File,
  onExit: () -> Unit,
) {
  var scale by remember { mutableFloatStateOf(1f) }
  var offset by remember { mutableStateOf(Offset.Zero) }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(Color.Black)
      .pointerInput(Unit) {
        detectTransformGestures { _, pan, zoom, _ ->
          val newScale = (scale * zoom).coerceIn(1f, 5f)
          scale = newScale
          offset = if (newScale > 1f) offset + pan else Offset.Zero
        }
      }
      .pointerInput(Unit) {
        detectTapGestures(
          onDoubleTap = {
            if (scale > 1.05f) {
              scale = 1f
              offset = Offset.Zero
            } else {
              scale = 2.5f
            }
          },
        )
      },
  ) {
    AsyncImage(
      model = file,
      contentDescription = null,
      contentScale = ContentScale.Fit,
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer(
          scaleX = scale,
          scaleY = scale,
          translationX = offset.x,
          translationY = offset.y,
        ),
    )

    IconButton(
      onClick = onExit,
      modifier = Modifier
        .align(Alignment.TopEnd)
        .padding(top = 40.dp, end = 12.dp)
        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(999.dp)),
    ) {
      Icon(Icons.Default.FullscreenExit, contentDescription = "Exit fullscreen", tint = Color.White)
    }
  }
}

@Composable
private fun MetaLine(
  label: String,
  value: String,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodySmall,
      fontFamily = FontFamily.Monospace,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
  val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
  cm.setPrimaryClip(ClipData.newPlainText(label, text))
  Toast.makeText(context, "Copied $label", Toast.LENGTH_SHORT).show()
}

private fun openUrlInBrowser(context: Context, url: String) {
  runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
  }.onFailure {
    Toast.makeText(context, "Cannot open URL", Toast.LENGTH_SHORT).show()
  }
}

private fun shareVaultImage(context: Context, file: File, mimeType: String) {
  if (!file.exists()) return
  runCatching {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
      type = mimeType
      putExtra(Intent.EXTRA_STREAM, uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share image"))
  }.onFailure {
    Toast.makeText(context, "Unable to share image", Toast.LENGTH_SHORT).show()
  }
}
