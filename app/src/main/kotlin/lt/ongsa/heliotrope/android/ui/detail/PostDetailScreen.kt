package lt.ongsa.heliotrope.android.ui.detail

import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import lt.ongsa.heliotrope.android.data.autotag.AutoTagManager
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.util.normalizeUrl
import lt.ongsa.heliotrope.android.domain.util.parseTagInputs
import lt.ongsa.heliotrope.android.ui.components.LocalVaultImageCache
import lt.ongsa.heliotrope.android.ui.components.shareVaultImage
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.transition.LocalDetailVisitController
import lt.ongsa.heliotrope.android.ui.transition.ScreenCornerRadiiPx
import lt.ongsa.heliotrope.android.ui.transition.VisitHeroOverlay
import lt.ongsa.heliotrope.android.ui.transition.VisitPhase
import lt.ongsa.heliotrope.android.ui.transition.applyPopGuardResistance
import lt.ongsa.heliotrope.android.ui.transition.isNonEdgeBackEvent

/**
 * Multi-post pager detail view backed by the active Gallery query results.
 * - Always renders with a 100% opaque background (never cross-fades over the Search/Gallery page).
 * - Horizontal swipe pages smoothly through [initialPosts] with idle `N ± 2` background prefetch
 *   and zero mid-swipe recomposition.
 * - Pull-down from scroll top (and OS predictive back) shrinks the entire opaque page into a 2D
 *   rounded card following the finger; releasing to dismiss smoothly shrinks the page + hero into
 *   the Gallery cell while immediately releasing touch input to the Gallery underneath.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailPagerScreen(
  initialPosts: List<PostSummary>,
  initialIndex: Int,
  isTopLayer: Boolean = true,
  repository: VaultRepository,
  autoTagManager: AutoTagManager? = null,
  onBack: () -> Unit,
  onTagClick: (TagEntity) -> Unit,
  onOpenAutoTagSettings: (() -> Unit)? = null,
  onCurrentPageChanged: (index: Int, post: PostSummary) -> Unit = { _, _ -> },
  onSubModeChanged: (Boolean) -> Unit = {},
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val imageCache = LocalVaultImageCache.current
  val visitController = LocalDetailVisitController.current
  val revision by repository.revision.collectAsState()

  var posts by remember(initialPosts) { mutableStateOf(initialPosts) }
  if (posts.isEmpty()) {
    LaunchedEffect(Unit) { onBack() }
    return
  }

  val safeInitialPage = initialIndex.coerceIn(0, (posts.size - 1).coerceAtLeast(0))
  val pagerState = rememberPagerState(initialPage = safeInitialPage, pageCount = { posts.size })

  val latestPosts by rememberUpdatedState(posts)
  val latestOnBack by rememberUpdatedState(onBack)
  val latestOnPageChanged by rememberUpdatedState(onCurrentPageChanged)

  var editingSha by remember { mutableStateOf<String?>(null) }
  var fullscreenTarget by remember { mutableStateOf<Pair<String, File>?>(null) }
  var deleteTargetSha by remember { mutableStateOf<String?>(null) }

  fun setEditing(sha: String?) {
    editingSha = sha
    onSubModeChanged(sha != null || fullscreenTarget != null)
  }

  fun setFullscreen(target: Pair<String, File>?) {
    fullscreenTarget = target
    onSubModeChanged(editingSha != null || target != null)
  }

  val isEditing = editingSha != null
  val isFullscreen = fullscreenTarget != null
  val isVisitInteractive = visitController?.isInteractive ?: true

  // Shared in-memory detail cache invalidated when repository revision advances, avoiding duplicate
  // SQLite reads between the TopAppBar actions and individual pager pages.
  val detailCache = remember(revision) { HashMap<String, PostDetail>() }

  var editBaseline by remember { mutableStateOf<PostDetail?>(null) }
  var showDiscardEditDialog by remember { mutableStateOf(false) }
  var editTags by remember { mutableStateOf<List<TagEntity>>(emptyList()) }
  var editTagInput by remember { mutableStateOf("") }
  var editTagSuggestions by remember { mutableStateOf<List<TagWithCount>>(emptyList()) }
  var editSources by remember { mutableStateOf<List<String>>(emptyList()) }
  var editSourceInput by remember { mutableStateOf("") }
  var editNote by remember { mutableStateOf("") }

  val hasUnsavedEditChanges = remember(
    editBaseline,
    editTags,
    editTagInput,
    editSources,
    editSourceInput,
    editNote,
  ) {
    val baseline = editBaseline ?: return@remember false
    editTags.map { it.id }.toSet() != baseline.tags.map { it.id }.toSet() ||
      editTagInput.isNotBlank() ||
      editSources != baseline.sources ||
      normalizeUrl(editSourceInput).isNotEmpty() ||
      editNote.trim() != baseline.note.orEmpty().trim()
  }

  fun exitEditMode() {
    showDiscardEditDialog = false
    editBaseline = null
    setEditing(null)
  }

  fun requestExitEdit() {
    if (hasUnsavedEditChanges) {
      showDiscardEditDialog = true
    } else {
      exitEditMode()
    }
  }

  fun saveCurrentEdit(detailToSave: PostDetail) {
    val pendingTagText = editTagInput
    val pendingSource = normalizeUrl(editSourceInput)
    val finalSources = if (pendingSource.isNotEmpty()) {
      (editSources + pendingSource).distinct()
    } else {
      editSources
    }
    val finalNote = editNote
    val currentTags = editTags
    editTagInput = ""
    editSourceInput = ""
    editSources = finalSources
    showDiscardEditDialog = false
    scope.launch {
      val extra = parseTagInputs(pendingTagText).map { repository.resolveOrCreateTag(it) }
      val finalTags = (currentTags + extra).distinctBy { it.id }
      editTags = finalTags
      repository.updatePostMetadata(
        sha256 = detailToSave.sha256,
        newTags = finalTags,
        newSources = finalSources,
        newNote = finalNote,
      )
      exitEditMode()
    }
  }

  val latestRequestExitEdit by rememberUpdatedState(::requestExitEdit)

  // Direct references to each page's ScrollState so pull-down dismiss reads `value == 0` inside
  // pointerInput without ever reading `scrollState.value` in composition (0 recomps/frame).
  val pageScrollStates = remember { mutableStateMapOf<String, ScrollState>() }
  val initialOpeningSha = remember(safeInitialPage) { posts[safeInitialPage].sha256 }

  // Feed live horizontal pager + vertical scroll displacement into VisitHeroOverlay during Opening
  // (read strictly in layout/draw phase -> 0 recompositions, never retargets the spring!).
  DisposableEffect(visitController, pagerState, initialOpeningSha) {
    val controller = visitController
    if (controller != null) {
      controller.openContentOffsetReader = {
        val scrollY = pageScrollStates[initialOpeningSha]?.value?.toFloat() ?: 0f
        val pageWidth = pagerState.layoutInfo.pageSize.toFloat()
        val pageDelta = (pagerState.currentPage - safeInitialPage) + pagerState.currentPageOffsetFraction
        Offset(x = -pageDelta * pageWidth, y = -scrollY)
      }
    }
    onDispose {
      if (controller != null) {
        controller.openContentOffsetReader = null
      }
    }
  }

  fun mediaFileForSummary(summary: PostSummary): File? =
    if (summary.extension.isNotEmpty()) {
      repository.mediaFileFor(summary.sha256, summary.extension)
    } else {
      null
    }

  // Only enable beyondViewportPageCount = 1 AFTER the opening zoom finishes so Frame 0 composes
  // only 1 page with zero off-screen layout/SQLite/bitmap work during the zoom.
  var pagerPreloadEnabled by remember(visitController) {
    mutableStateOf(visitController == null || visitController.phase == VisitPhase.Resting)
  }
  LaunchedEffect(visitController, pagerState) {
    if (!pagerPreloadEnabled) {
      snapshotFlow {
        (visitController == null || visitController.phase == VisitPhase.Resting) &&
          !pagerState.isScrollInProgress
      }.first { it }
      pagerPreloadEnabled = true
    }
  }

  // Sync hero target and hidden Gallery grid scroll ONLY after each swipe settles.
  LaunchedEffect(pagerState) {
    snapshotFlow { pagerState.settledPage }
      .distinctUntilChanged()
      .collect { page ->
        val currentPosts = latestPosts
        val idx = page.coerceIn(0, (currentPosts.size - 1).coerceAtLeast(0))
        val summary = currentPosts.getOrNull(idx) ?: return@collect
        visitController?.syncActiveHero(summary.sha256, mediaFileForSummary(summary))
        latestOnPageChanged(idx, summary)
      }
  }

  // Proactively warm RAM hero cache (1600px) and in-memory detailCache for N±1 and N±2
  // sequentially ONLY while idle (settled + Resting). Uses collectLatest so starting another
  // swipe cancels remaining prefetch work immediately without flooding CPU cores.
  LaunchedEffect(pagerState, revision, visitController) {
    snapshotFlow {
      val isIdle = !pagerState.isScrollInProgress &&
        (visitController == null || visitController.phase == VisitPhase.Resting)
      if (isIdle) pagerState.settledPage else -1
    }
      .distinctUntilChanged()
      .collectLatest { settledPage ->
        if (settledPage < 0) return@collectLatest
        val currentPosts = latestPosts
        for (delta in intArrayOf(1, -1, 2, -2)) {
          val neighbor = currentPosts.getOrNull(settledPage + delta) ?: continue
          if (detailCache[neighbor.sha256] == null) {
            repository.getPostDetail(neighbor.sha256)?.let { detailCache[neighbor.sha256] = it }
          }
          mediaFileForSummary(neighbor)?.let { file ->
            imageCache.prefetchHero(neighbor.sha256, file)
          }
        }
      }
  }

  LaunchedEffect(revision, autoTagManager) {
    autoTagManager?.getOrRefreshVaultLookup(repository, revision)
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

  // OS predictive back edge swipe drives 2D rounded-card finger-follow for the currently visible page!
  // Non-edge Back presses (EDGE_NONE / (0, 0)) skip interactive drag and trigger a clean hero close.
  PredictiveBackHandler(
    enabled = isTopLayer && isVisitInteractive && visitController != null && !isEditing && !isFullscreen,
  ) { backEvents ->
    var hasEdgeGesture = false
    var startTouchX: Float? = null
    var startTouchY: Float? = null
    var lastOffset: Offset? = null
    val velocityTracker = VelocityTracker()
    val currentSummary = latestPosts.getOrNull(pagerState.currentPage)
    val targetSha = currentSummary?.sha256
    if (currentSummary != null && visitController?.activeSha != currentSummary.sha256) {
      visitController?.syncActiveHero(currentSummary.sha256, mediaFileForSummary(currentSummary))
    }
    try {
      backEvents.collect { ev ->
        if (isNonEdgeBackEvent(ev)) return@collect
        hasEdgeGesture = true
        val baseX = startTouchX ?: ev.touchX.also { startTouchX = it }
        val baseY = startTouchY ?: ev.touchY.also { startTouchY = it }
        val rawDx = ev.touchX - baseX
        val sign = if (ev.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val dx = if (abs(rawDx) > 1f) {
          rawDx * 0.9f
        } else {
          sign * ev.progress * (visitController?.dismissThresholdPx ?: 600f) * 0.9f
        }
        val dy = (ev.touchY - baseY) * 0.85f
        val offset = Offset(dx, dy)
        if (offset != lastOffset) {
          lastOffset = offset
          val timeMs = ev.frameTimeMillis.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
          velocityTracker.addPosition(timeMs, offset)
        }
        if (targetSha != null) {
          visitController?.updatePredictiveBack(
            sha256 = targetSha,
            offset = offset,
            progress = ev.progress,
          )
        }
      }
      if (visitController != null) {
        visitController.startClosing(
          velocity = if (hasEdgeGesture) velocityTracker.calculateVelocity() else Velocity.Zero,
          onClosed = latestOnBack,
        )
      } else {
        latestOnBack()
      }
    } catch (_: CancellationException) {
      if (hasEdgeGesture) {
        visitController?.cancelDrag(velocity = velocityTracker.calculateVelocity())
      }
    }
  }

  val editBackWidthPx = with(LocalDensity.current) {
    LocalConfiguration.current.screenWidthDp.dp.toPx().coerceAtLeast(1f)
  }
  var isExitingEditBack by remember { mutableStateOf(false) }

  // Zoom-based rubber-band predictive back while editing metadata: gently shrinks into a 2D
  // floating card with resistance, then springs back to full screen and exits edit mode on release.
  // Non-edge Back presses (EDGE_NONE / (0, 0)) exit edit mode directly without rubber-band flash.
  PredictiveBackHandler(enabled = isTopLayer && isVisitInteractive && isEditing && !isFullscreen) { backEvents ->
    var hasEdgeGesture = false
    var startTouchX: Float? = null
    var startTouchY: Float? = null
    val currentSummary = latestPosts.getOrNull(pagerState.currentPage)
    val targetSha = currentSummary?.sha256
    if (currentSummary != null && visitController?.activeSha != currentSummary.sha256) {
      visitController?.syncActiveHero(currentSummary.sha256, mediaFileForSummary(currentSummary))
    }
    try {
      backEvents.collect { ev ->
        if (isNonEdgeBackEvent(ev)) return@collect
        hasEdgeGesture = true
        isExitingEditBack = true
        val baseX = startTouchX ?: ev.touchX.also { startTouchX = it }
        val baseY = startTouchY ?: ev.touchY.also { startTouchY = it }
        val sign = if (ev.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val rawDx = ev.touchX - baseX
        val rawDy = ev.touchY - baseY
        val effectiveDx = if (abs(rawDx) > 1f) rawDx else sign * ev.progress * editBackWidthPx * 0.5f
        val rubberDx = applyPopGuardResistance(effectiveDx, editBackWidthPx) * 0.65f
        val rubberDy = applyPopGuardResistance(rawDy, editBackWidthPx) * 0.65f
        val rubberProgress = (ev.progress * 0.35f).coerceIn(0f, 0.35f)
        if (targetSha != null) {
          visitController?.updatePredictiveBack(
            sha256 = targetSha,
            offset = Offset(rubberDx, rubberDy),
            progress = rubberProgress,
          )
        }
      }
      isExitingEditBack = false
      if (hasEdgeGesture) {
        visitController?.cancelDrag()
      }
      latestRequestExitEdit()
    } catch (_: CancellationException) {
      isExitingEditBack = false
      if (hasEdgeGesture) {
        visitController?.cancelDrag()
      }
    }
  }
  BackHandler(enabled = isTopLayer && isVisitInteractive && isFullscreen) { setFullscreen(null) }

  val currentFullscreen = fullscreenTarget
  if (currentFullscreen != null) {
    FullscreenZoomableImage(
      file = currentFullscreen.second,
      sha256 = currentFullscreen.first,
      onExit = { setFullscreen(null) },
    )
    return
  }

  val pendingDeleteSha = deleteTargetSha
  if (pendingDeleteSha != null) {
    AlertDialog(
      onDismissRequest = { deleteTargetSha = null },
      title = { Text("Delete post?") },
      text = { Text("This writes a delete tombstone to the op-log and removes the local media file from the vault.") },
      confirmButton = {
        TextButton(
          onClick = {
            deleteTargetSha = null
            scope.launch {
              repository.deletePost(pendingDeleteSha)
              imageCache.evictPost(pendingDeleteSha)
              val remaining = posts.filterNot { it.sha256 == pendingDeleteSha }
              if (remaining.isEmpty()) {
                onBack()
              } else {
                posts = remaining
              }
            }
          },
        ) {
          Text("Delete", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = {
        TextButton(onClick = { deleteTargetSha = null }) { Text("Cancel") }
      },
    )
  }

  if (showDiscardEditDialog) {
    AlertDialog(
      onDismissRequest = { showDiscardEditDialog = false },
      title = { Text("Unsaved changes") },
      text = { Text("You have unsaved edits to this post's metadata.") },
      confirmButton = {
        Row {
          TextButton(onClick = { exitEditMode() }) {
            Text("Discard", color = MaterialTheme.colorScheme.error)
          }
          TextButton(
            onClick = {
              val detail = editBaseline ?: editingSha?.let { detailCache[it] }
              if (detail != null) {
                saveCurrentEdit(detail)
              } else {
                exitEditMode()
              }
            },
          ) {
            Text("Save")
          }
        }
      },
      dismissButton = {
        TextButton(onClick = { showDiscardEditDialog = false }) {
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

  // Pull-down-to-dismiss gesture intercepts downward drags on PointerEventPass.Initial ONLY when
  // the current page started at scroll == 0 and the user deliberately swipes downward.
  // In edit mode it applies the same zoom rubber-band resistance as predictive back and exits edit
  // mode on a deliberate pull-down release.
  val latestIsEditing by rememberUpdatedState(isEditing)
  val pullDownGestureMod = if (isVisitInteractive && !isFullscreen && visitController != null) {
    Modifier.pointerInput(visitController, editBackWidthPx) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!visitController.isInteractive) return@awaitEachGesture
        val currentSummary = latestPosts.getOrNull(pagerState.currentPage) ?: return@awaitEachGesture
        val currentSha = currentSummary.sha256
        val editingAtDown = latestIsEditing
        val viewportTop = visitController.detailViewportTop ?: 0f
        val startedInViewport = down.position.y >= viewportTop
        val startedAtTop = (pageScrollStates[currentSha]?.value ?: 0) == 0
        val hitBounds = visitController.heroOverlayRect ?: visitController.detailHeroBounds
        val startedOnHero = !editingAtDown && startedInViewport && hitBounds?.contains(down.position) == true

        val touchSlop = viewConfiguration.touchSlop
        val velocityTracker = VelocityTracker()
        velocityTracker.addPointerInputChange(down)

        var lockedPullDown = false
        var startOffset = Offset.Zero
        var dragOrigin = down.position
        var lastRawDy = 0f

        while (true) {
          val event = awaitPointerEvent(pass = PointerEventPass.Initial)
          val change = event.changes.firstOrNull { it.id == down.id } ?: break

          val dx = change.position.x - down.position.x
          val dy = change.position.y - down.position.y

          if (!change.pressed) {
            if (!lockedPullDown && startedOnHero) {
              val awayFromBackEdge =
                down.position.x > visitController.edgeGuardPx &&
                  down.position.x < (size.width - visitController.edgeGuardPx)
              val isCleanTap =
                event.type == PointerEventType.Release &&
                  change.changedToUp() &&
                  awayFromBackEdge &&
                  visitController.phase == VisitPhase.Resting &&
                  pagerState.currentPageOffsetFraction == 0f &&
                  hypot(dx, dy) < touchSlop
              if (isCleanTap) {
                mediaFileForSummary(currentSummary)?.let { setFullscreen(currentSummary.sha256 to it) }
              }
            }
            break
          }

          if (change.positionChangeIgnoreConsumed() != Offset.Zero) {
            velocityTracker.addPointerInputChange(change)
          }

          if (!lockedPullDown) {
            val absX = abs(dx)
            val absY = abs(dy)
            if (absX > touchSlop || absY > touchSlop) {
              val isPullDownFromTop = startedInViewport &&
                startedAtTop &&
                dy > 0f &&
                absY > absX * 1.15f &&
                abs(pagerState.currentPageOffsetFraction) < 0.02f
              val grabbedOffset = if (isPullDownFromTop) {
                if (visitController.activeSha != currentSha) {
                  visitController.syncActiveHero(currentSha, mediaFileForSummary(currentSummary))
                }
                visitController.beginDirectDrag(currentSha)
              } else {
                null
              }
              if (grabbedOffset != null) {
                startOffset = grabbedOffset
                dragOrigin = change.position
                lockedPullDown = true
                if (editingAtDown) {
                  isExitingEditBack = true
                }
                change.consume()
              } else {
                // Non-downward swipe (horizontal pager, vertical scroll, or top bar): ignore and
                // let child gesture handlers own the gesture untouched.
                break
              }
            }
          } else {
            change.consume()
            val rawX = change.position.x - dragOrigin.x
            val rawY = change.position.y - dragOrigin.y
            lastRawDy = rawY
            if (editingAtDown) {
              val rubberDx = applyPopGuardResistance(rawX, editBackWidthPx) * 0.65f
              val clampedRawY = if (rawY < 0f) rawY * 0.25f else rawY
              val rubberDy = applyPopGuardResistance(clampedRawY, editBackWidthPx) * 0.65f
              val rubberProgress = (clampedRawY.coerceAtLeast(0f) / visitController.dismissThresholdPx * 0.35f)
                .coerceIn(0f, 0.35f)
              visitController.updatePredictiveBack(
                sha256 = currentSha,
                offset = Offset(rubberDx, rubberDy),
                progress = rubberProgress,
              )
            } else {
              // Full 1:1 2D finger following (soft rubber-band only if pushed upward past origin).
              val nextX = startOffset.x + rawX
              val nextY = if (startOffset.y + rawY < 0f) (startOffset.y + rawY) * 0.25f else startOffset.y + rawY
              visitController.updateDirectDrag(Offset(nextX, nextY))
            }
          }
        }

        if (lockedPullDown) {
          val velocity = velocityTracker.calculateVelocity()
          if (editingAtDown) {
            isExitingEditBack = false
            visitController.cancelDrag()
            if (lastRawDy > visitController.dismissThresholdPx * 0.55f || velocity.y > 1200f) {
              latestRequestExitEdit()
            }
          } else {
            visitController.finishDirectDrag(
              velocity = velocity,
              onClosed = latestOnBack,
            )
          }
        }
      }
    }
  } else {
    Modifier
  }

  val bgColor = MaterialTheme.colorScheme.background
  val touchBlockMod = if (isVisitInteractive) Modifier.pointerInput(Unit) {} else Modifier

  // Outer stationary box handles hit-testing in fixed screen coordinates (zero drag feedback jitter)
  // and immediately becomes pass-through once this visit enters Closing.
  Box(
    modifier = Modifier
      .fillMaxSize()
      .then(touchBlockMod)
      .then(pullDownGestureMod),
  ) {
    // Subtle dark dim scrim on the underlying Gallery/Search page behind the opaque Detail card
    // (matches PushLayerContainer's scrim, drawn purely in draw phase -> 0 recomps).
    if (visitController != null) {
      val darkScrimScale = if (isSystemInDarkTheme()) 0.45f / 0.18f else 1f
      Box(
        modifier = Modifier
          .fillMaxSize()
          .drawBehind {
            val scrimAlpha = (visitController.backdropScrimAlpha * darkScrimScale).coerceIn(0f, 1f)
            if (scrimAlpha > 0.001f) {
              drawRect(Color.Black, alpha = scrimAlpha)
            }
          },
      )
    }

    // Layer A: Fixed screen-space opaque rounded card clip for ALL animated phases (Opening,
    // Dragging, SnappingBack, Closing). Uses live 4-corner display/window radii and hosts BOTH
    // Layer B (page content) and VisitHeroOverlay so the hero inherits the exact rounded outline.
    Box(
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer {
          val clipRect = visitController?.containerClipRect
          if (clipRect != null) {
            shape = RoundedRectClipShape(clipRect, visitController.containerCornerRadiiPx)
            clip = true
            shadowElevation = visitController.containerElevationDp.toPx()
          } else {
            shape = RectangleShape
            clip = false
            shadowElevation = 0f
          }
        }
        .background(bgColor),
    ) {
      // Layer B: Detail page content transformed 1:1 with the hero image across EVERY phase
      // (Opening, Dragging, SnappingBack, and Closing) using TransformOrigin(0f, 0f).
      Box(
        modifier = Modifier
          .fillMaxSize()
          .graphicsLayer {
            val controller = visitController ?: return@graphicsLayer
            val pt = controller.pageTransform
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = pt.scale
            scaleY = pt.scale
            translationX = pt.translationX
            translationY = pt.translationY
          },
      ) {
        Column(modifier = Modifier.fillMaxSize()) {
          PostDetailTopBar(
            posts = posts,
            pagerState = pagerState,
            pageScrollStates = pageScrollStates,
            repository = repository,
            revision = revision,
            detailCache = detailCache,
            isEditing = isEditing,
            hasUnsavedEditChanges = hasUnsavedEditChanges,
            isExitingEditBack = isExitingEditBack,
            onBackClick = {
              if (!isVisitInteractive) return@PostDetailTopBar
              if (isEditing) {
                requestExitEdit()
              } else if (visitController != null) {
                val currentSummary = posts.getOrNull(pagerState.currentPage)
                if (currentSummary != null && visitController.activeSha != currentSummary.sha256) {
                  visitController.syncActiveHero(currentSummary.sha256, mediaFileForSummary(currentSummary))
                }
                visitController.startClosing(onClosed = onBack)
              } else {
                onBack()
              }
            },
            onShareClick = { detail ->
              if (!isVisitInteractive) return@PostDetailTopBar
              val file = if (detail.extension.isNotEmpty()) {
                repository.mediaFileFor(detail.sha256, detail.extension)
              } else {
                null
              }
              if (file != null) {
                shareVaultImage(context, file, detail.mimeType)
              }
            },
            onToggleEditClick = { detail ->
              if (!isVisitInteractive) return@PostDetailTopBar
              if (editingSha == detail.sha256) {
                saveCurrentEdit(detail)
              } else {
                editBaseline = detail
                editTags = detail.tags
                editTagInput = ""
                editTagSuggestions = emptyList()
                editSources = detail.sources
                editSourceInput = ""
                editNote = detail.note.orEmpty()
                setEditing(detail.sha256)
              }
            },
            onDeleteClick = { detail ->
              if (isVisitInteractive) deleteTargetSha = detail.sha256
            },
          )

          HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = if (pagerPreloadEnabled) 1 else 0,
            key = { posts[it].sha256 },
            userScrollEnabled = isVisitInteractive && !isEditing && !isFullscreen,
            modifier = Modifier
              .weight(1f)
              .fillMaxWidth()
              .onGloballyPositioned { coords ->
                visitController?.registerDetailViewportTop(coords)
              },
          ) { page ->
            val summary = posts[page]
            val isPageEditing = editingSha == summary.sha256
            PostDetailPageBody(
              pageIndex = page,
              pagerState = pagerState,
              summary = summary,
              repository = repository,
              autoTagManager = autoTagManager,
              revision = revision,
              detailCache = detailCache,
              isEditing = isPageEditing,
              editTags = if (isPageEditing) editTags else emptyList(),
              editTagInput = if (isPageEditing) editTagInput else "",
              editTagSuggestions = if (isPageEditing) editTagSuggestions else emptyList(),
              editSources = if (isPageEditing) editSources else emptyList(),
              editSourceInput = if (isPageEditing) editSourceInput else "",
              editNote = if (isPageEditing) editNote else "",
              onRegisterScrollState = { sha, state -> pageScrollStates[sha] = state },
              onUnregisterScrollState = { sha, state ->
                if (pageScrollStates[sha] === state) pageScrollStates.remove(sha)
              },
              onTagClick = onTagClick,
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
              onAcceptAutoTagSuggestions = { added ->
                editTags = (editTags + added).distinctBy { it.id }
              },
              onOpenAutoTagSettings = onOpenAutoTagSettings,
              onRemoveTag = { t -> editTags = editTags.filterNot { it.id == t.id } },
              onSourceInputChange = { editSourceInput = it },
              onAddSource = { commitEditSource() },
              onRemoveSource = { s -> editSources = editSources - s },
              onNoteChange = { editNote = it },
            )
          }
        }
      }

      if (visitController != null) {
        VisitHeroOverlay(controller = visitController)
      }
    }
  }
}

private data class RoundedRectClipShape(
  private val rect: Rect,
  private val corners: ScreenCornerRadiiPx,
) : Shape {
  override fun createOutline(
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
  ): Outline = if (corners.maxRadius > 0.5f) {
    Outline.Rounded(
      RoundRect(
        rect = rect,
        topLeft = CornerRadius(corners.topLeft, corners.topLeft),
        topRight = CornerRadius(corners.topRight, corners.topRight),
        bottomRight = CornerRadius(corners.bottomRight, corners.bottomRight),
        bottomLeft = CornerRadius(corners.bottomLeft, corners.bottomLeft),
      ),
    )
  } else {
    Outline.Rectangle(rect)
  }
}

/**
 * Isolated top bar so reading `pagerState.currentPage` only recomposes the title text, never
 * the surrounding `HorizontalPager` or any detail page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PostDetailTopBar(
  posts: List<PostSummary>,
  pagerState: PagerState,
  pageScrollStates: Map<String, ScrollState>,
  repository: VaultRepository,
  revision: Long,
  detailCache: MutableMap<String, PostDetail>,
  isEditing: Boolean,
  hasUnsavedEditChanges: Boolean,
  isExitingEditBack: Boolean,
  onBackClick: () -> Unit,
  onShareClick: (PostDetail) -> Unit,
  onToggleEditClick: (PostDetail) -> Unit,
  onDeleteClick: (PostDetail) -> Unit,
) {
  val currentIndex = pagerState.currentPage.coerceIn(0, (posts.size - 1).coerceAtLeast(0))
  val currentSummary = posts[currentIndex]
  val currentSha = currentSummary.sha256
  var activeDetail by remember(currentSha) {
    mutableStateOf(detailCache[currentSha])
  }
  val isScrolled by remember(currentSha) {
    derivedStateOf { (pageScrollStates[currentSha]?.value ?: 0) > 0 }
  }
  val scrolledSurfaceColor = MaterialTheme.colorScheme.surfaceContainer
  val headerBg by animateColorAsState(
    targetValue = if (isScrolled) scrolledSurfaceColor else scrolledSurfaceColor.copy(alpha = 0f),
    label = "detailHeaderBg",
  )
  val dividerAlpha by animateFloatAsState(
    targetValue = if (isScrolled) 0.24f else 0f,
    label = "detailHeaderDivider",
  )

  LaunchedEffect(currentSha, revision) {
    activeDetail = detailCache[currentSha]
      ?: repository.getPostDetail(currentSha)?.also { detailCache[currentSha] = it }
  }

  Column {
    TopAppBar(
      colors = TopAppBarDefaults.topAppBarColors(
        containerColor = headerBg,
      ),
      navigationIcon = {
        val navButtonBg by animateColorAsState(
          targetValue = if (isExitingEditBack) {
            MaterialTheme.colorScheme.errorContainer
          } else {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0f)
          },
          label = "detailNavBtnBg",
        )
        TactileIconButton(
          onClick = onBackClick,
          modifier = Modifier
            .clip(CircleShape)
            .background(navButtonBg),
        ) {
          Icon(
            imageVector = if (isEditing) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = if (isEditing) "Discard changes" else "Back",
            tint = if (isExitingEditBack) {
              MaterialTheme.colorScheme.error
            } else {
              MaterialTheme.colorScheme.onSurface
            },
          )
        }
      },
      title = {
        Column {
          Text(
            text = currentSummary.sha256.take(10),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.titleMedium,
          )
          val subtitleText = when {
            isExitingEditBack && hasUnsavedEditChanges -> "Release to discard"
            isExitingEditBack -> "Release to exit edit"
            isEditing && hasUnsavedEditChanges -> "Unsaved changes"
            isEditing -> "Editing"
            posts.size > 1 -> "${currentIndex + 1} / ${posts.size}"
            else -> null
          }
          if (subtitleText != null) {
            Text(
              text = subtitleText,
              fontFamily = if (isEditing) FontFamily.Default else FontFamily.Monospace,
              style = MaterialTheme.typography.labelSmall,
              color = if (isExitingEditBack) {
                MaterialTheme.colorScheme.error
              } else if (isEditing) {
                MaterialTheme.colorScheme.primary
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
            )
          }
        }
      },
      actions = {
        val detail = activeDetail
        if (detail != null) {
          if (!isEditing) {
            TactileIconButton(onClick = { onShareClick(detail) }) {
              Icon(Icons.Default.Share, contentDescription = "Share image")
            }
          }
          TactileIconButton(onClick = { onToggleEditClick(detail) }) {
            Icon(
              imageVector = if (isEditing) Icons.Default.Check else Icons.Default.Edit,
              contentDescription = if (isEditing) "Save changes" else "Edit metadata",
            )
          }
          if (!isEditing) {
            TactileIconButton(onClick = { onDeleteClick(detail) }) {
              Icon(Icons.Default.Delete, contentDescription = "Delete post", tint = MaterialTheme.colorScheme.error)
            }
          }
        }
      },
    )
    HorizontalDivider(
      color = MaterialTheme.colorScheme.outline.copy(alpha = dividerAlpha),
    )
  }
}

@Composable
private fun PostDetailPageBody(
  pageIndex: Int,
  pagerState: PagerState,
  summary: PostSummary,
  repository: VaultRepository,
  autoTagManager: AutoTagManager?,
  revision: Long,
  detailCache: MutableMap<String, PostDetail>,
  isEditing: Boolean,
  editTags: List<TagEntity>,
  editTagInput: String,
  editTagSuggestions: List<TagWithCount>,
  editSources: List<String>,
  editSourceInput: String,
  editNote: String,
  onRegisterScrollState: (String, ScrollState) -> Unit,
  onUnregisterScrollState: (String, ScrollState) -> Unit,
  onTagClick: (TagEntity) -> Unit,
  onTagInputChange: (String) -> Unit,
  onCommitTags: () -> Unit,
  onSelectTagSuggestion: (TagEntity) -> Unit,
  onAcceptAutoTagSuggestions: (List<TagEntity>) -> Unit,
  onOpenAutoTagSettings: (() -> Unit)?,
  onRemoveTag: (TagEntity) -> Unit,
  onSourceInputChange: (String) -> Unit,
  onAddSource: () -> Unit,
  onRemoveSource: (String) -> Unit,
  onNoteChange: (String) -> Unit,
) {
  val visitController = LocalDetailVisitController.current
  val scrollState = rememberScrollState()

  // Hydrate immediately when this page is active, already warmed in detailCache (0ms RAM hit from
  // N±2 prefetch -> zero metadata pop-in while swiping), or when idle. Only cold off-screen
  // neighbors defer until the opening zoom / scroll settles.
  var hydrated by remember(summary.sha256) {
    mutableStateOf(
      pagerState.currentPage == pageIndex ||
        detailCache[summary.sha256] != null ||
        (!pagerState.isScrollInProgress && (visitController == null || visitController.phase == VisitPhase.Resting)),
    )
  }

  var post by remember(summary.sha256) {
    mutableStateOf(detailCache[summary.sha256])
  }

  DisposableEffect(summary.sha256, scrollState) {
    onRegisterScrollState(summary.sha256, scrollState)
    onDispose { onUnregisterScrollState(summary.sha256, scrollState) }
  }

  LaunchedEffect(summary.sha256, pageIndex, visitController) {
    if (!hydrated) {
      snapshotFlow {
        pagerState.currentPage == pageIndex ||
          (!pagerState.isScrollInProgress && (visitController == null || visitController.phase == VisitPhase.Resting))
      }.first { it }
      hydrated = true
    }
  }

  LaunchedEffect(summary.sha256, revision, hydrated) {
    if (!hydrated) return@LaunchedEffect
    val cached = detailCache[summary.sha256]
    post = cached ?: repository.getPostDetail(summary.sha256)?.also {
      detailCache[summary.sha256] = it
    }
  }

  val effectiveExt = post?.extension ?: summary.extension
  val effectiveW = post?.width?.takeIf { it > 0 } ?: summary.width
  val effectiveH = post?.height?.takeIf { it > 0 } ?: summary.height
  val heroAspectRatio = remember(effectiveW, effectiveH) {
    if (effectiveW > 0 && effectiveH > 0) {
      (effectiveW.toFloat() / effectiveH.toFloat()).coerceIn(0.35f, 3.0f)
    } else {
      1f
    }
  }
  val mediaFile = remember(summary.sha256, effectiveExt) {
    if (effectiveExt.isNotEmpty()) repository.mediaFileFor(summary.sha256, effectiveExt) else null
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .imePadding()
      .verticalScroll(scrollState, enabled = visitController?.isInteractive != false),
  ) {
    PostDetailHeroImage(
      sha256 = summary.sha256,
      mediaFile = mediaFile,
      aspectRatio = heroAspectRatio,
      loadFullHero = hydrated,
    )

    val current = post
    if (hydrated && current != null) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        if (isEditing) {
          PostMetadataEditForm(
            postSha256 = current.sha256,
            mediaFile = mediaFile,
            repository = repository,
            autoTagManager = autoTagManager,
            tags = editTags,
            tagInput = editTagInput,
            tagSuggestions = editTagSuggestions,
            sources = editSources,
            sourceInput = editSourceInput,
            note = editNote,
            onTagInputChange = onTagInputChange,
            onCommitTags = onCommitTags,
            onSelectTagSuggestion = onSelectTagSuggestion,
            onAcceptAutoTagSuggestions = onAcceptAutoTagSuggestions,
            onRemoveTag = onRemoveTag,
            onSourceInputChange = onSourceInputChange,
            onAddSource = onAddSource,
            onRemoveSource = onRemoveSource,
            onNoteChange = onNoteChange,
            onOpenAutoTagSettings = onOpenAutoTagSettings,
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

/**
 * Single-post standalone wrapper (e.g., opened straight after Import before returning to Gallery).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailScreen(
  sha256: String,
  isTopLayer: Boolean = true,
  repository: VaultRepository,
  autoTagManager: AutoTagManager? = null,
  onBack: () -> Unit,
  onTagClick: (TagEntity) -> Unit,
  onOpenAutoTagSettings: (() -> Unit)? = null,
  onSubModeChanged: (Boolean) -> Unit = {},
) {
  var loaded by remember(sha256) { mutableStateOf<PostDetail?>(null) }
  var hasChecked by remember(sha256) { mutableStateOf(false) }

  LaunchedEffect(sha256) {
    loaded = repository.getPostDetail(sha256)
    hasChecked = true
  }

  val detail = loaded
  if (hasChecked && detail == null) {
    Scaffold(
      topBar = {
        TopAppBar(
          navigationIcon = {
            TactileIconButton(onClick = onBack) {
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

  if (detail != null) {
    val summary = remember(detail) {
      PostSummary(
        sha256 = detail.sha256,
        mimeType = detail.mimeType,
        extension = detail.extension,
        width = detail.width,
        height = detail.height,
        fileSize = detail.fileSize,
        createdAt = detail.createdAt,
        updatedAt = detail.updatedAt,
      )
    }
    PostDetailPagerScreen(
      initialPosts = listOf(summary),
      initialIndex = 0,
      isTopLayer = isTopLayer,
      repository = repository,
      autoTagManager = autoTagManager,
      onBack = onBack,
      onTagClick = onTagClick,
      onOpenAutoTagSettings = onOpenAutoTagSettings,
      onSubModeChanged = onSubModeChanged,
    )
  }
}
