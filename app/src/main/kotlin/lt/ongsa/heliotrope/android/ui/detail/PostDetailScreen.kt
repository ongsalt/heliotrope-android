package lt.ongsa.heliotrope.android.ui.detail

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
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
import lt.ongsa.heliotrope.android.ui.transition.LocalZoomTransitionRegistry
import lt.ongsa.heliotrope.android.ui.transition.ZoomPhase
import lt.ongsa.heliotrope.android.ui.transition.computeFloatingDragRect
import lt.ongsa.heliotrope.android.ui.transition.shouldCommitLeftSwipeDismiss
import lt.ongsa.heliotrope.android.ui.transition.thumbnailCacheKey

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PostDetailScreen(
  sha256: String,
  initialExtension: String = "",
  initialWidth: Int = 0,
  initialHeight: Int = 0,
  repository: VaultRepository,
  onBack: () -> Unit,
  onTagClick: (TagEntity) -> Unit,
) {
  val context = LocalContext.current
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val zoomRegistry = LocalZoomTransitionRegistry.current
  val revision by repository.revision.collectAsState()

  var post by remember(sha256) { mutableStateOf<PostDetail?>(null) }
  var hasLoaded by remember(sha256) { mutableStateOf(false) }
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

  // Single-source-of-truth interruptible state machine:
  //   1. `phase` — explicit transition phase
  //   2. `heroRect` — ONE 4D Animatable<Rect> preserving exact position & velocity across every interruption
  //   3. `pageProgress` — ONE 0f..1f Animatable driving detail page chrome & Gallery depth
  val initialThumbRect = remember(sha256) { zoomRegistry.boundsOf(sha256) }
  val heroRect: Animatable<Rect, AnimationVector4D> = remember(sha256) {
    Animatable(initialThumbRect ?: Rect.Zero, Rect.VectorConverter)
  }
  val pageProgress = remember(sha256) { Animatable(0f) }

  var phase by remember(sha256) { mutableStateOf(ZoomPhase.OPENING) }
  var heroSlotRect by remember(sha256) { mutableStateOf<Rect?>(null) }
  var activeDragRect by remember(sha256) { mutableStateOf<Rect?>(null) }
  var activeDragProgress by remember(sha256) { mutableStateOf<Float?>(null) }
  var hasStartedInitialOpen by remember(sha256) { mutableStateOf(false) }
  var transitionJob by remember(sha256) { mutableStateOf<Job?>(null) }

  val dismissThresholdPx = with(density) { 230.dp.toPx() }
  val rectOpenSpring = remember { spring<Rect>(dampingRatio = 0.85f, stiffness = 380f) }
  val rectReturnSpring = remember { spring<Rect>(dampingRatio = 0.88f, stiffness = 430f) }
  val pageOpenSpring = remember { spring<Float>(dampingRatio = 1f, stiffness = 360f) }
  val pageDismissSpring = remember { spring<Float>(dampingRatio = 1f, stiffness = 480f) }

  DisposableEffect(sha256) {
    zoomRegistry.activeDetailSha256 = sha256
    onDispose {
      if (zoomRegistry.activeDetailSha256 == sha256) {
        zoomRegistry.activeDetailSha256 = null
        zoomRegistry.detailVisibility = 0f
      }
    }
  }

  fun finishDismissPop() {
    if (phase == ZoomPhase.DISMISSED) return
    phase = ZoomPhase.DISMISSED
    zoomRegistry.activeDetailSha256 = null
    zoomRegistry.detailVisibility = 0f
    onBack()
  }

  fun animateToOpen(initialVelocity: Offset? = null) {
    val targetSlot = heroSlotRect ?: return
    val pendingDragRect = activeDragRect
    val pendingDragProg = activeDragProgress
    transitionJob?.cancel()
    phase = ZoomPhase.OPENING
    transitionJob = scope.launch {
      try {
        if (pendingDragRect != null) heroRect.snapTo(pendingDragRect)
        if (pendingDragProg != null) pageProgress.snapTo(pendingDragProg)
        activeDragRect = null
        activeDragProgress = null
        coroutineScope {
          launch {
            if (initialVelocity != null) {
              heroRect.animateTo(
                targetValue = targetSlot,
                animationSpec = rectOpenSpring,
                initialVelocity = Rect(initialVelocity.x, initialVelocity.y, initialVelocity.x, initialVelocity.y),
              )
            } else {
              // Preserves live 4D spring velocity automatically on mid-flight interruption!
              heroRect.animateTo(
                targetValue = targetSlot,
                animationSpec = rectOpenSpring,
              )
            }
          }
          launch {
            pageProgress.animateTo(1f, pageOpenSpring)
          }
        }
        phase = ZoomPhase.SETTLED
      } catch (_: CancellationException) {
        // Cleanly interrupted by another gesture or back press; leave current phase & rect intact.
      }
    }
  }

  fun animateToDismiss(initialVelocity: Offset? = null) {
    if (phase == ZoomPhase.DISMISSED) return
    val currentSlot = heroSlotRect
    val fromSettled = phase == ZoomPhase.SETTLED
    val pendingDragRect = activeDragRect
    val pendingDragProg = activeDragProgress
    transitionJob?.cancel()
    phase = ZoomPhase.DISMISSING

    transitionJob = scope.launch {
      try {
        when {
          pendingDragRect != null -> heroRect.snapTo(pendingDragRect)
          fromSettled && currentSlot != null -> heroRect.snapTo(currentSlot)
        }
        if (pendingDragProg != null) pageProgress.snapTo(pendingDragProg)
        activeDragRect = null
        activeDragProgress = null

        val thumbTarget = zoomRegistry.boundsOf(sha256)
        val fallbackTarget = heroRect.value.let { cur ->
          val w = cur.width * 0.65f
          val h = cur.height * 0.65f
          val cx = cur.center.x - dismissThresholdPx * 0.55f
          val cy = cur.center.y
          Rect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        }
        val target = thumbTarget ?: fallbackTarget

        coroutineScope {
          launch {
            if (initialVelocity != null) {
              heroRect.animateTo(
                targetValue = target,
                animationSpec = rectReturnSpring,
                initialVelocity = Rect(initialVelocity.x, initialVelocity.y, initialVelocity.x, initialVelocity.y),
              )
            } else {
              heroRect.animateTo(
                targetValue = target,
                animationSpec = rectReturnSpring,
              )
            }
          }
          launch {
            pageProgress.animateTo(0f, pageDismissSpring)
          }
        }
        finishDismissPop()
      } catch (_: CancellationException) {
        // Interrupted mid-dismiss (e.g. user caught the flying image!); do NOT pop.
      }
    }
  }

  // Trigger initial open animation as soon as the hero slot's real on-screen Rect is measured.
  LaunchedEffect(sha256, heroSlotRect) {
    val slot = heroSlotRect ?: return@LaunchedEffect
    if (hasStartedInitialOpen) return@LaunchedEffect
    hasStartedInitialOpen = true
    val startThumb = zoomRegistry.boundsOf(sha256)
    if (startThumb != null) {
      heroRect.snapTo(startThumb)
    } else {
      // Fallback if opened from ImportScreen (thumbnail not in Gallery yet): subtle center zoom
      val w = slot.width * 0.88f
      val h = slot.height * 0.88f
      heroRect.snapTo(
        Rect(
          slot.center.x - w / 2f,
          slot.center.y - h / 2f,
          slot.center.x + w / 2f,
          slot.center.y + h / 2f,
        ),
      )
    }
    animateToOpen()
  }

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
  val heroAspectRatio = remember(effectiveW, effectiveH) {
    if (effectiveW > 0 && effectiveH > 0) {
      (effectiveW.toFloat() / effectiveH.toFloat()).coerceIn(0.68f, 1.85f)
    } else {
      1f
    }
  }

  val mediaFile = remember(sha256, effectiveExt) {
    if (effectiveExt.isNotEmpty()) repository.mediaFileFor(sha256, effectiveExt) else null
  }
  val heroImageRequest = remember(mediaFile, sha256) {
    mediaFile?.let { file ->
      ImageRequest.Builder(context)
        .data(file)
        .placeholderMemoryCacheKey(thumbnailCacheKey(sha256))
        .build()
    }
  }

  // Keep live Gallery background scale/dim synchronized continuously with active progress.
  val currentPageProgress = (activeDragProgress ?: pageProgress.value).coerceIn(0f, 1f)
  val pageAlpha = ((currentPageProgress - 0.10f) / 0.90f).coerceIn(0f, 1f)
  zoomRegistry.detailVisibility = pageAlpha

  // Android 15/16/17 native Predictive Back — directly seeks the exact same `heroRect` & `pageProgress`!
  PredictiveBackHandler(
    enabled = !isEditing && !isFullscreen && phase != ZoomPhase.DISMISSED,
  ) { progressFlow ->
    transitionJob?.cancel()
    val anchorRect = activeDragRect ?: if (phase == ZoomPhase.SETTLED) {
      heroSlotRect ?: heroRect.value
    } else {
      heroRect.value
    }
    activeDragRect = null
    activeDragProgress = null
    if (anchorRect != Rect.Zero) {
      heroRect.snapTo(anchorRect)
    }
    phase = ZoomPhase.PREDICTIVE_BACK

    try {
      progressFlow.collect { backEvent ->
        val p = backEvent.progress.coerceIn(0f, 1f)
        val dir = if (backEvent.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
        val (rect, _) = computeFloatingDragRect(
          anchorRect = anchorRect,
          dx = dir * p * dismissThresholdPx * 0.82f,
          dy = 0f,
          dismissThresholdPx = dismissThresholdPx,
        )
        heroRect.snapTo(rect)
        pageProgress.snapTo((1f - p * 1.35f).coerceIn(0f, 1f))
      }
      animateToDismiss()
    } catch (_: CancellationException) {
      animateToOpen()
    }
  }

  val current = post
  if (hasLoaded && current == null) {
    Scaffold(
      topBar = {
        TopAppBar(
          navigationIcon = {
            IconButton(onClick = { finishDismissPop() }) {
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
    FullscreenZoomableImage(
      file = mediaFile,
      onExit = { isFullscreen = false },
    )
    return
  }

  if (showDeleteDialog && current != null) {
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
              finishDismissPop()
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

  // Single stationary root gesture detector:
  // - Never competes with a duplicate pointerInput
  // - Calls snapTo() directly inside awaitEachGesture (zero coroutine lag/races!)
  // - Yields vertical scrolls cleanly to verticalScroll
  // - Never mistakes a canceled/consumed predictive-back gesture for a tap-to-fullscreen!
  val rootGestureModifier = Modifier.pointerInput(sha256, isEditing, isFullscreen) {
    if (isEditing || isFullscreen) return@pointerInput
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false)
      // Do not touch gesture if system Predictive Back already owns the state machine
      if (phase == ZoomPhase.PREDICTIVE_BACK || phase == ZoomPhase.DISMISSED) return@awaitEachGesture

      val hitRect: Rect = (activeDragRect ?: if (phase == ZoomPhase.SETTLED) heroSlotRect else heroRect.value)
        ?: return@awaitEachGesture
      if (!hitRect.contains(down.position)) return@awaitEachGesture

      val startPhase = phase
      val touchSlop = viewConfiguration.touchSlop
      val velocityTracker = VelocityTracker()
      velocityTracker.addPosition(down.uptimeMillis, down.position)

      var lockedSwipe = false
      var anchorRect: Rect = hitRect
      var dragStartPos = down.position
      var lastDx = 0f

      while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: break

        // If system Predictive Back took over mid-gesture, bail out cleanly!
        if (phase == ZoomPhase.PREDICTIVE_BACK) {
          lockedSwipe = false
          break
        }

        val dx = change.position.x - down.position.x
        val dy = change.position.y - down.position.y

        if (!change.pressed) {
          if (!lockedSwipe) {
            val edgeMarginPx = with(density) { 28.dp.toPx() }
            val awayFromSystemBackEdge =
              down.position.x > edgeMarginPx && down.position.x < (size.width - edgeMarginPx)
            val isCleanTap =
              event.type == PointerEventType.Release &&
                change.changedToUp() &&
                awayFromSystemBackEdge &&
                hypot(dx, dy) < touchSlop
            if (isCleanTap) {
              if (startPhase == ZoomPhase.DISMISSING) {
                animateToOpen()
              } else if (startPhase == ZoomPhase.SETTLED && phase == ZoomPhase.SETTLED && mediaFile != null) {
                isFullscreen = true
              }
            }
          }
          break
        }

        if (change.isConsumed) {
          if (lockedSwipe) {
            animateToOpen()
            lockedSwipe = false
          }
          break
        }

        velocityTracker.addPosition(change.uptimeMillis, change.position)

        if (!lockedSwipe) {
          val absX = abs(dx)
          val absY = abs(dy)
          if (absX > touchSlop || absY > touchSlop) {
            val shouldCatchInFlight = startPhase == ZoomPhase.OPENING || startPhase == ZoomPhase.DISMISSING
            val isLeftHorizontalSwipe = dx < 0f && absX > absY * 1.15f
            if (isLeftHorizontalSwipe || shouldCatchInFlight) {
              transitionJob?.cancel()
              anchorRect = activeDragRect ?: if (phase == ZoomPhase.SETTLED) {
                heroSlotRect ?: hitRect
              } else {
                heroRect.value
              }
              dragStartPos = change.position
              activeDragRect = anchorRect
              activeDragProgress = pageProgress.value
              phase = ZoomPhase.DRAGGING_SWIPE
              lockedSwipe = true
              change.consume()
            } else {
              break
            }
          }
        } else {
          change.consume()
          val dragDx = (change.position.x - dragStartPos.x).coerceAtMost(48f)
          val dragDy = change.position.y - dragStartPos.y
          lastDx = dragDx
          val (newRect, fraction) = computeFloatingDragRect(
            anchorRect = anchorRect,
            dx = dragDx,
            dy = dragDy,
            dismissThresholdPx = dismissThresholdPx,
          )
          // Synchronous zero-coroutine state update — true 1:1 120Hz tracking!
          activeDragRect = newRect
          activeDragProgress = (1f - fraction * 1.4f).coerceIn(0f, 1f)
        }
      }

      if (lockedSwipe && phase == ZoomPhase.DRAGGING_SWIPE) {
        val vel = velocityTracker.calculateVelocity()
        if (shouldCommitLeftSwipeDismiss(lastDx, vel.x, dismissThresholdPx)) {
          animateToDismiss(initialVelocity = Offset(vel.x, vel.y))
        } else {
          animateToOpen(initialVelocity = Offset(vel.x, vel.y))
        }
      }
    }
  }

  val isHeroFloating = phase != ZoomPhase.SETTLED

  Box(
    modifier = Modifier
      .fillMaxSize()
      .then(rootGestureModifier),
  ) {
    // Layer 0: Detail page (background, top bar, tags, sources, note, metadata)
    Scaffold(
      containerColor = MaterialTheme.colorScheme.background.copy(alpha = pageAlpha),
      topBar = {
        TopAppBar(
          modifier = Modifier.graphicsLayer { alpha = pageAlpha },
          colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background.copy(alpha = pageAlpha),
          ),
          navigationIcon = {
            IconButton(
              onClick = {
                if (isEditing) isEditing = false else animateToDismiss()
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
                Icon(
                  Icons.Default.Delete,
                  contentDescription = "Delete post",
                  tint = MaterialTheme.colorScheme.error,
                )
              }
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
        // Aspect-ratio-matched hero slot (reports live root coordinates for seamless handoff)
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(heroAspectRatio)
            .onGloballyPositioned { coords ->
              heroSlotRect = coords.boundsInRoot()
            },
          contentAlignment = Alignment.Center,
        ) {
          if (!isHeroFloating && heroImageRequest != null) {
            AsyncImage(
              model = heroImageRequest,
              contentDescription = null,
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          }
        }

        if (current != null) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .graphicsLayer {
                alpha = pageAlpha
                translationY = (1f - pageAlpha) * 28.dp.toPx()
              }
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

    // Layer 1: Single unified floating hero image driven directly by activeDragRect or heroRect
    val rect = activeDragRect ?: heroRect.value
    if (isHeroFloating && heroImageRequest != null && rect.width > 0f && rect.height > 0f) {
      val detachFactor = (1f - currentPageProgress).coerceIn(0f, 1f)
      val cornerDp = when (phase) {
        ZoomPhase.DRAGGING_SWIPE, ZoomPhase.PREDICTIVE_BACK -> lerp(0f, 20f, detachFactor).dp
        ZoomPhase.OPENING -> lerp(6f, 0f, currentPageProgress).dp
        ZoomPhase.DISMISSING -> lerp(0f, 16f, currentPageProgress).dp
        else -> 0.dp
      }
      val elevationDp = when (phase) {
        ZoomPhase.DRAGGING_SWIPE, ZoomPhase.PREDICTIVE_BACK -> lerp(0f, 16f, detachFactor).dp
        ZoomPhase.OPENING, ZoomPhase.DISMISSING -> lerp(0f, 10f, currentPageProgress * (1f - currentPageProgress) * 4f).dp
        else -> 0.dp
      }
      val floatingAlpha = if (phase == ZoomPhase.DISMISSING && zoomRegistry.boundsOf(sha256) == null) {
        currentPageProgress
      } else {
        1f
      }
      val shape = RoundedCornerShape(cornerDp)

      Box(
        modifier = Modifier
          .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
          .size(
            width = with(density) { rect.width.toDp() },
            height = with(density) { rect.height.toDp() },
          )
          .graphicsLayer { alpha = floatingAlpha }
          .shadow(elevation = elevationDp, shape = shape, clip = false)
          .clip(shape),
      ) {
        AsyncImage(
          model = heroImageRequest,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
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
