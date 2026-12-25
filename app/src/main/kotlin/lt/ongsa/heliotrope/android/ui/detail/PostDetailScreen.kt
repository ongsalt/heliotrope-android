package lt.ongsa.heliotrope.android.ui.detail

import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.ui.components.shareVaultImage
import lt.ongsa.heliotrope.android.ui.transition.HeroPhase
import lt.ongsa.heliotrope.android.ui.transition.LocalHeroTransitionController
import lt.ongsa.heliotrope.android.ui.transition.buildHeroImageRequest

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailScreen(
  sha256: String,
  initialExtension: String = "",
  initialWidth: Int = 0,
  initialHeight: Int = 0,
  isTopLayer: Boolean = true,
  repository: VaultRepository,
  onBack: () -> Unit,
  onTagClick: (TagEntity) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val heroController = LocalHeroTransitionController.current
  val revision by repository.revision.collectAsState()
  val scrollState = rememberScrollState()

  var post by remember(sha256) { mutableStateOf<PostDetail?>(null) }
  var hasLoaded by remember(sha256) { mutableStateOf(false) }
  var isEditing by remember(sha256) { mutableStateOf(false) }
  var isFullscreen by remember(sha256) { mutableStateOf(false) }
  var showDeleteDialog by remember(sha256) { mutableStateOf(false) }

  var editTags by remember(sha256) { mutableStateOf<List<TagEntity>>(emptyList()) }
  var editTagInput by remember(sha256) { mutableStateOf("") }
  var editTagSuggestions by remember(sha256) { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var editSources by remember(sha256) { mutableStateOf<List<String>>(emptyList()) }
  var editSourceInput by remember(sha256) { mutableStateOf("") }
  var editNote by remember(sha256) { mutableStateOf("") }

  // Draw-phase chrome alpha reader -> ZERO recompositions of PostDetailScreen while animating!
  val readChromeAlpha: () -> Float = {
    val controller = heroController
    if (controller != null && controller.activeSha == sha256) {
      controller.chromeAlpha
    } else {
      1f
    }
  }

  // Android OS predictive back edge swipe tracks actual 2D finger coordinates over the live Gallery
  // and commits directly from that EXACT release rect into the Gallery cell!
  PredictiveBackHandler(
    enabled = isTopLayer && heroController != null && !isEditing && !isFullscreen,
  ) { backEvents ->
    var startTouchX: Float? = null
    var startTouchY: Float? = null
    var lastOffset: Offset? = null
    val velocityTracker = VelocityTracker()
    try {
      backEvents.collect { ev ->
        val baseX = startTouchX ?: ev.touchX.also { startTouchX = it }
        val baseY = startTouchY ?: ev.touchY.also { startTouchY = it }
        val rawDx = ev.touchX - baseX
        val sign = if (ev.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val dx = if (abs(rawDx) > 1f) {
          rawDx * 0.9f
        } else {
          sign * ev.progress * (heroController?.dismissThresholdPx ?: 600f) * 0.9f
        }
        val dy = (ev.touchY - baseY) * 0.85f
        val offset = Offset(dx, dy)
        if (offset != lastOffset) {
          lastOffset = offset
          velocityTracker.addPosition(SystemClock.uptimeMillis(), offset)
        }
        heroController?.updatePredictiveBack(
          sha256 = sha256,
          offset = offset,
          progress = ev.progress,
        )
      }
      if (heroController != null) {
        heroController.commitDismiss(
          velocity = velocityTracker.calculateVelocity(),
          onPopRoute = onBack,
        )
      } else {
        onBack()
      }
    } catch (_: CancellationException) {
      heroController?.cancelDrag()
    }
  }

  BackHandler(enabled = isTopLayer && isEditing) { isEditing = false }
  BackHandler(enabled = isTopLayer && isFullscreen) { isFullscreen = false }

  LaunchedEffect(sha256, revision) {
    val loaded = repository.getPostDetail(sha256)
    post = loaded
    hasLoaded = true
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

  val effectiveExt = post?.extension ?: initialExtension
  val effectiveW = post?.width?.takeIf { it > 0 } ?: initialWidth
  val effectiveH = post?.height?.takeIf { it > 0 } ?: initialHeight
  // Match true image aspect ratio (no aggressive 0.68..1.85 crop) so remeasure-to-bounds
  // morphs smoothly from the square thumbnail to the uncropped image with zero crop mismatch.
  val heroAspectRatio = remember(effectiveW, effectiveH) {
    if (effectiveW > 0 && effectiveH > 0) {
      (effectiveW.toFloat() / effectiveH.toFloat()).coerceIn(0.35f, 3.0f)
    } else {
      1f
    }
  }
  val mediaFile = remember(sha256, effectiveExt) {
    if (effectiveExt.isNotEmpty()) repository.mediaFileFor(sha256, effectiveExt) else null
  }
  val heroImageRequest = remember(mediaFile, sha256) {
    mediaFile?.let { file -> buildHeroImageRequest(context, file, sha256) }
  }

  val current = post
  if (hasLoaded && current == null) {
    Scaffold(
      topBar = {
        TopAppBar(
          navigationIcon = {
            IconButton(
              onClick = {
                heroController?.clearImmediately()
                onBack()
              },
            ) {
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

  if (isFullscreen && mediaFile != null) {
    FullscreenZoomableImage(file = mediaFile, onExit = { isFullscreen = false })
    return
  }

  if (showDeleteDialog && current != null) {
    AlertDialog(
      onDismissRequest = { showDeleteDialog = false },
      title = { Text("Delete post?") },
      text = { Text("This writes a delete tombstone to the op-log and removes the local media file from the vault.") },
      confirmButton = {
        TextButton(
          onClick = {
            showDeleteDialog = false
            scope.launch {
              repository.deletePost(current.sha256)
              heroController?.clearImmediately()
              onBack()
            }
          },
        ) {
          Text("Delete", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") }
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

  val gesturesEnabled = !isEditing && !isFullscreen

  val swipeGestureMod = if (gesturesEnabled && heroController != null) {
    Modifier.pointerInput(sha256, heroController) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val hitBounds = heroController.displayRect ?: heroController.detailHeroBounds
        val startedOnHero = hitBounds?.contains(down.position) == true

        val touchSlop = viewConfiguration.touchSlop
        val velocityTracker = VelocityTracker()
        velocityTracker.addPosition(down.uptimeMillis, down.position)

        var lockedSwipe = false
        var startOffset = Offset.Zero
        var dragOrigin = down.position

        while (true) {
          val event = awaitPointerEvent()
          val change = event.changes.firstOrNull { it.id == down.id } ?: break

          val dx = change.position.x - down.position.x
          val dy = change.position.y - down.position.y

          if (!change.pressed) {
            if (!lockedSwipe && startedOnHero) {
              val awayFromBackEdge =
                down.position.x > heroController.edgeGuardPx &&
                  down.position.x < (size.width - heroController.edgeGuardPx)
              val isCleanTap =
                event.type == PointerEventType.Release &&
                  change.changedToUp() &&
                  awayFromBackEdge &&
                  heroController.phase == HeroPhase.Resting &&
                  hypot(dx, dy) < touchSlop
              if (isCleanTap && mediaFile != null) {
                isFullscreen = true
              }
            }
            break
          }

          if (change.isConsumed) {
            if (lockedSwipe) {
              heroController.cancelDrag()
              lockedSwipe = false
            }
            break
          }

          velocityTracker.addPosition(change.uptimeMillis, change.position)

          if (!lockedSwipe) {
            val absX = abs(dx)
            val absY = abs(dy)
            if (absX > touchSlop || absY > touchSlop) {
              val isRightSwipe = dx > 0f && absX > absY * 1.2f
              val catchingMidAir = heroController.phase == HeroPhase.SnappingBack ||
                heroController.phase == HeroPhase.Opening
              if (isRightSwipe || catchingMidAir) {
                startOffset = heroController.beginDirectDrag(sha256)
                dragOrigin = change.position
                lockedSwipe = true
                change.consume()
              } else {
                // Vertical scroll or leftward drag -> yield cleanly (use OS edge back for left).
                break
              }
            }
          } else {
            change.consume()
            // 1:1 2D finger following for swipe-right dismiss (soft rubber-band if pushed left).
            val rawX = startOffset.x + (change.position.x - dragOrigin.x)
            val nextX = if (rawX < 0f) rawX * 0.25f else rawX
            val nextY = startOffset.y + (change.position.y - dragOrigin.y)
            heroController.updateDirectDrag(Offset(nextX, nextY))
          }
        }

        if (lockedSwipe) {
          heroController.finishDirectDrag(
            velocity = velocityTracker.calculateVelocity(),
            onPopRoute = onBack,
          )
        }
      }
    }
  } else {
    Modifier
  }

  val bgColor = MaterialTheme.colorScheme.background

  Box(
    modifier = Modifier
      .fillMaxSize()
      .drawBehind {
        val a = readChromeAlpha()
        if (a > 0.001f) {
          drawRect(color = bgColor, alpha = a)
        }
      }
      // Prevent taps on empty detail space from falling through to the live Gallery underneath.
      .pointerInput(Unit) {}
      .then(swipeGestureMod),
  ) {
    Column(modifier = Modifier.fillMaxSize()) {
      TopAppBar(
        modifier = Modifier.graphicsLayer { alpha = readChromeAlpha() },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = Color.Transparent,
        ),
        navigationIcon = {
          IconButton(
            onClick = {
              if (isEditing) {
                isEditing = false
              } else if (heroController != null) {
                heroController.commitDismiss(onPopRoute = onBack)
              } else {
                onBack()
              }
            },
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        },
        title = {
          Text(
            text = sha256.take(10),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.titleMedium,
          )
        },
        actions = {
          if (mediaFile != null) {
            IconButton(onClick = { isFullscreen = true }) {
              Icon(Icons.Default.Fullscreen, contentDescription = "Fullscreen zoom")
            }
          }
          if (current != null && mediaFile != null) {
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
              Icon(Icons.Default.Delete, contentDescription = "Delete post", tint = MaterialTheme.colorScheme.error)
            }
          }
        },
      )

      Column(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .onGloballyPositioned { coords ->
            heroController?.registerDetailViewportTop(coords)
          }
          .imePadding()
          .verticalScroll(scrollState),
      ) {
        PostDetailHeroImage(
          sha256 = sha256,
          imageRequest = heroImageRequest,
          aspectRatio = heroAspectRatio,
        )

        if (current != null) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .graphicsLayer { alpha = readChromeAlpha() }
              .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
          ) {
            if (isEditing) {
              PostMetadataEditForm(
                tags = editTags,
                tagInput = editTagInput,
                tagSuggestions = editTagSuggestions,
                sources = editSources,
                sourceInput = editSourceInput,
                note = editNote,
                onTagInputChange = { next ->
                  if (next.endsWith(" ") && !next.trimEnd().endsWith(":")) {
                    commitEditTags(next)
                  } else {
                    editTagInput = next
                  }
                },
                onCommitTags = { commitEditTags() },
                onSelectTagSuggestion = { t ->
                  editTagInput = ""
                  editTagSuggestions = emptyList()
                  editTags = (editTags + t).distinctBy { it.id }
                },
                onRemoveTag = { t -> editTags = editTags.filterNot { it.id == t.id } },
                onSourceInputChange = { editSourceInput = it },
                onAddSource = { commitEditSource() },
                onRemoveSource = { s -> editSources = editSources - s },
                onNoteChange = { editNote = it },
                onCancel = { isEditing = false },
                onSave = {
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
              )
            } else {
              PostMetadataView(post = current, onTagClick = onTagClick)
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
            PostTechnicalMetadataCard(post = current)
            Spacer(Modifier.navigationBarsPadding())
          }
        }
      }
    }
  }
}
