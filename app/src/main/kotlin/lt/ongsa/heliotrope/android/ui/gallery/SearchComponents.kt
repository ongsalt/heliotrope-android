package lt.ongsa.heliotrope.android.ui.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.time.Duration.Companion.milliseconds
import lt.ongsa.heliotrope.android.data.prefs.SearchEditorStyle
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.ui.components.HeliotropeTopAppBar
import lt.ongsa.heliotrope.android.ui.theme.TactileIconButton
import lt.ongsa.heliotrope.android.ui.theme.pressScaleFeedback
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor
import lt.ongsa.heliotrope.android.ui.transition.perceptualSpring

/**
 * M3-lookalike pinned AppBarWithSearch for Search Results, built directly on [HeliotropeTopAppBar]
 * so scrolled container color (`background -> surfaceContainer`), hairline divider, height, and
 * insets match Home and every other top-level screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchResultsTopBar(
  state: GalleryState,
  scrollBehavior: TopAppBarScrollBehavior,
  onBack: () -> Unit,
) {
  val palette = rememberSearchQueryPalette()
  val pillInteraction = remember { MutableInteractionSource() }
  val pillShape = RoundedCornerShape(999.dp)
  val filters = state.activeFilters

  HeliotropeTopAppBar(
    scrollBehavior = scrollBehavior,
    onBack = onBack,
    title = {
      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .padding(end = 4.dp)
          .height(44.dp)
          .pressScaleFeedback(
            interactionSource = pillInteraction,
            pressedScale = 0.985f,
            pressedAlpha = 1f,
          )
          .clip(pillShape)
          .clickable(
            interactionSource = pillInteraction,
            indication = LocalIndication.current,
            onClick = state::openSearchEditor,
          ),
        shape = pillShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
      ) {
        Row(
          modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = if (filters.isNotEmpty()) {
              MaterialTheme.colorScheme.primary
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(18.dp),
          )
          Spacer(Modifier.width(10.dp))

          if (filters.isEmpty()) {
            Text(
              text = "Search vault",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f),
            )
          } else {
            val (firstLabel, firstNs) = searchFilterHiddenNamespaceLabel(filters.first())
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Text(
                text = firstLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = palette.colorFor(firstNs),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
              )
              if (filters.size > 1) {
                Surface(
                  shape = RoundedCornerShape(999.dp),
                  color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                  Text(
                    text = "+${filters.size - 1}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                  )
                }
              }
            }
          }

          if (state.isLoaded) {
            Spacer(Modifier.width(8.dp))
            Text(
              text = state.posts.size.toString(),
              style = MaterialTheme.typography.labelSmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              softWrap = false,
            )
          }
        }
      }
    },
    actions = {
      TactileIconButton(onClick = state::toggleSortOrder) {
        Icon(
          imageVector = Icons.Default.SwapVert,
          contentDescription = if (state.sortOrder == SortOrder.NEWEST) "Newest first" else "Oldest first",
          tint = if (state.sortOrder == SortOrder.OLDEST) {
            MaterialTheme.colorScheme.primary
          } else {
            MaterialTheme.colorScheme.onSurfaceVariant
          },
        )
      }
    },
  )
}

/**
 * Full-screen Search Editor overlay backed by [SearchEditorState].
 */
@Composable
fun SearchEditorOverlay(
  state: SearchEditorState,
  activeFilters: List<SearchFilter>,
  allowBack: Boolean,
) {
  val focusManager = LocalFocusManager.current
  val keyboardController = LocalSoftwareKeyboardController.current
  val editorStyle by state.editorStyle.collectAsState()
  val recentQueries by state.recentQueries.collectAsState()
  val palette = rememberSearchQueryPalette()
  val visualTransformation = remember(palette) { SearchQueryVisualTransformation(palette) }

  // Wait past frame 0 so navigating from Home renders Search Results first, then plays the
  // editor enter animation smoothly while PushLayerContainer slides into view.
  LaunchedEffect(state, state.shouldAutoOpen) {
    if (state.shouldAutoOpen) {
      withFrameNanos { }
      delay(45L)
      state.consumeAutoOpen(activeFilters)
    }
  }

  fun hideImeAndClose() {
    focusManager.clearFocus(force = true)
    keyboardController?.hide()
    state.close()
  }

  fun hideImeAndSubmit(raw: String = state.queryValue.text) {
    focusManager.clearFocus(force = true)
    keyboardController?.hide()
    state.submit(raw)
  }

  // Always close Search Editor back to Search Results first (even when query is empty).
  BackHandler(enabled = allowBack && state.isOpen) {
    hideImeAndClose()
  }

  AnimatedVisibility(
    visibleState = state.visibleState,
    enter = fadeIn(animationSpec = tween(durationMillis = 220)) +
      scaleIn(
        initialScale = 0.94f,
        animationSpec = perceptualSpring(duration = 320.milliseconds, bounce = 0f),
      ),
    exit = fadeOut(animationSpec = tween(durationMillis = 150)) +
      scaleOut(
        targetScale = 0.95f,
        animationSpec = tween(durationMillis = 150),
      ),
    modifier = Modifier.fillMaxSize(),
  ) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(state.isOpen, editorStyle) {
      if (state.isOpen) {
        try {
          focusRequester.requestFocus()
        } catch (_: IllegalStateException) {
          // Focus node not attached yet on teardown.
        }
        keyboardController?.show()
      }
    }

    when (editorStyle) {
      SearchEditorStyle.KEYBOARD_STRIP -> {
        KeyboardStripSearchEditor(
          state = state,
          recentQueries = recentQueries,
          palette = palette,
          visualTransformation = visualTransformation,
          focusRequester = focusRequester,
          onSubmit = ::hideImeAndSubmit,
          onDismiss = ::hideImeAndClose,
        )
      }

      SearchEditorStyle.M3_SEARCH_VIEW -> {
        M3ListSearchEditor(
          state = state,
          recentQueries = recentQueries,
          palette = palette,
          visualTransformation = visualTransformation,
          focusRequester = focusRequester,
          onSubmit = ::hideImeAndSubmit,
          onDismiss = ::hideImeAndClose,
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyboardStripSearchEditor(
  state: SearchEditorState,
  recentQueries: List<String>,
  palette: SearchQueryPalette,
  visualTransformation: SearchQueryVisualTransformation,
  focusRequester: FocusRequester,
  onSubmit: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val value = state.queryValue
  val activeToken = state.activeToken
  val suggestions = state.suggestions

  Surface(
    modifier = Modifier.fillMaxSize(),
    color = MaterialTheme.colorScheme.background,
  ) {
    Column(modifier = Modifier.fillMaxSize()) {
      // Full-screen unobstructed multiline canvas with floating circular controls overlaid on top.
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
      ) {
        Column(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 68.dp, bottom = 16.dp),
        ) {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 120.dp),
          ) {
            if (value.text.isEmpty()) {
              Text(
                text = "Search tags...",
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
              )
            }
            BasicTextField(
              value = value,
              onValueChange = state::updateQuery,
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp)
                .focusRequester(focusRequester),
              textStyle = TextStyle(
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 17.sp,
                lineHeight = 26.sp,
                fontFamily = FontFamily.Monospace,
              ),
              cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
              visualTransformation = visualTransformation,
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
              keyboardActions = KeyboardActions(onSearch = { onSubmit(value.text) }),
            )
          }

          if (value.text.isEmpty() && recentQueries.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = "Recent",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
              )
              Text(
                text = "Clear",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                  .clip(RoundedCornerShape(8.dp))
                  .clickable(onClick = state::clearRecentQueries)
                  .padding(horizontal = 8.dp, vertical = 4.dp),
              )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              recentQueries.forEach { query ->
                RecentQueryPill(
                  query = query,
                  palette = palette,
                  onClick = { onSubmit(query) },
                )
              }
            }
          }
        }

        // Truly floating circular controls overlaid at the top corners (text scrolls cleanly behind them).
        val floatingBorder = BorderStroke(
          width = 0.75.dp,
          color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
        )
        EditorCircleButton(
          icon = Icons.AutoMirrored.Filled.ArrowBack,
          contentDescription = "Close search editor",
          containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
          contentColor = MaterialTheme.colorScheme.onSurface,
          shadowElevation = 3.dp,
          border = floatingBorder,
          onClick = onDismiss,
          modifier = Modifier
            .align(Alignment.TopStart)
            .statusBarsPadding()
            .padding(start = 12.dp, top = 10.dp),
        )

        Row(
          modifier = Modifier
            .align(Alignment.TopEnd)
            .statusBarsPadding()
            .padding(end = 12.dp, top = 10.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          EditorCircleButton(
            icon = Icons.AutoMirrored.Filled.ViewList,
            contentDescription = "Switch to M3 list editor",
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shadowElevation = 3.dp,
            border = floatingBorder,
            onClick = state::toggleEditorStyle,
          )
          if (value.text.isNotEmpty()) {
            EditorCircleButton(
              icon = Icons.Default.Close,
              contentDescription = "Clear query",
              containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
              contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
              shadowElevation = 3.dp,
              border = floatingBorder,
              onClick = state::clearQuery,
            )
          }
          // Crisp circular search button (no count inside button, pressedAlpha = 1f for shadow).
          EditorCircleButton(
            icon = Icons.Default.Search,
            contentDescription = "Search",
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shadowElevation = 4.dp,
            onClick = { onSubmit(value.text) },
          )
        }
      }

      // Unified 2-row keyboard suggestion strip (both rows scroll together in lockstep).
      val stripScrollState = rememberScrollState()
      LaunchedEffect(activeToken?.raw) {
        stripScrollState.scrollTo(0)
      }

      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .imePadding()
          .navigationBarsPadding(),
        color = MaterialTheme.colorScheme.surfaceContainer,
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))

          Box(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(stripScrollState)
              .padding(horizontal = 12.dp, vertical = 8.dp),
          ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              if (activeToken == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  NamespacePrefixChip(TagNamespace.ARTIST) { state.insertNamespace(TagNamespace.ARTIST) }
                  NamespacePrefixChip(TagNamespace.CHARACTER) { state.insertNamespace(TagNamespace.CHARACTER) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  NamespacePrefixChip(TagNamespace.COPYRIGHT) { state.insertNamespace(TagNamespace.COPYRIGHT) }
                  NamespacePrefixChip(TagNamespace.META) { state.insertNamespace(TagNamespace.META) }
                }
              } else if (suggestions.isEmpty() && state.hasQueriedSuggestions) {
                Row(
                  modifier = Modifier.height(32.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = "No matching tags for \"${activeToken.raw}\"",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                  )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  SearchableNamespaces.forEach { ns ->
                    NamespacePrefixChip(ns) { state.insertNamespace(ns) }
                  }
                }
              } else {
                val row1 = suggestions.filterIndexed { index, _ -> index % 2 == 0 }
                val row2 = suggestions.filterIndexed { index, _ -> index % 2 == 1 }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  row1.forEach { item ->
                    StripSuggestionPill(item = item, onClick = { state.selectSuggestion(item) })
                  }
                }
                if (row2.isNotEmpty()) {
                  Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row2.forEach { item ->
                      StripSuggestionPill(item = item, onClick = { state.selectSuggestion(item) })
                    }
                  }
                } else {
                  Spacer(Modifier.height(32.dp))
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun M3ListSearchEditor(
  state: SearchEditorState,
  recentQueries: List<String>,
  palette: SearchQueryPalette,
  visualTransformation: SearchQueryVisualTransformation,
  focusRequester: FocusRequester,
  onSubmit: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val value = state.queryValue
  val activeToken = state.activeToken
  val suggestions = state.suggestions
  val headerBg = MaterialTheme.colorScheme.surfaceContainerHigh
  val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
  val inputScrollState = rememberScrollState()

  Surface(
    modifier = Modifier.fillMaxSize(),
    color = headerBg,
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding(),
    ) {
      // Fixed top action row
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .height(56.dp)
          .padding(start = 4.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TactileIconButton(onClick = onDismiss) {
          Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search editor")
        }
        Text(
          text = "Search",
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.weight(1f),
        )
        TactileIconButton(onClick = state::toggleEditorStyle) {
          Icon(
            imageVector = Icons.Default.ViewAgenda,
            contentDescription = "Switch to 2-row strip editor",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        if (value.text.isNotEmpty()) {
          TactileIconButton(onClick = state::clearQuery) {
            Icon(
              imageVector = Icons.Default.Close,
              contentDescription = "Clear query",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        Spacer(Modifier.width(4.dp))
        EditorCircleButton(
          icon = Icons.Default.Search,
          contentDescription = "Search",
          containerColor = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
          size = 40.dp,
          iconSize = 20.dp,
          shadowElevation = 2.dp,
          onClick = { onSubmit(value.text) },
        )
      }

      // 3.5-line capped multiline query box with dynamic edge fades + thin trailing scrollbar thumb.
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .padding(start = 16.dp, end = 12.dp, bottom = 10.dp)
          .heightIn(min = 34.dp, max = 86.dp),
      ) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(inputScrollState)
            .padding(end = 10.dp, top = 2.dp, bottom = 2.dp),
        ) {
          if (value.text.isEmpty()) {
            Text(
              text = "Search tags...",
              style = MaterialTheme.typography.bodyLarge,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
          }
          BasicTextField(
            value = value,
            onValueChange = state::updateQuery,
            modifier = Modifier
              .fillMaxWidth()
              .focusRequester(focusRequester),
            textStyle = TextStyle(
              color = MaterialTheme.colorScheme.onSurface,
              fontSize = 15.sp,
              lineHeight = 22.sp,
              fontFamily = FontFamily.Monospace,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = visualTransformation,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit(value.text) }),
          )
        }

        if (inputScrollState.value > 0) {
          Box(
            modifier = Modifier
              .align(Alignment.TopCenter)
              .fillMaxWidth()
              .height(14.dp)
              .background(Brush.verticalGradient(listOf(headerBg, Color.Transparent))),
          )
        }

        if (inputScrollState.value < inputScrollState.maxValue) {
          Box(
            modifier = Modifier
              .align(Alignment.BottomCenter)
              .fillMaxWidth()
              .height(16.dp)
              .background(Brush.verticalGradient(listOf(Color.Transparent, headerBg))),
          )
        }

        if (inputScrollState.maxValue > 0) {
          Canvas(
            modifier = Modifier
              .align(Alignment.CenterEnd)
              .fillMaxHeight()
              .width(3.dp),
          ) {
            val viewportH = size.height
            val contentH = viewportH + inputScrollState.maxValue.toFloat()
            val thumbH = (viewportH * (viewportH / contentH)).coerceAtLeast(18.dp.toPx())
            val progress = (inputScrollState.value.toFloat() / inputScrollState.maxValue.toFloat())
              .coerceIn(0f, 1f)
            val thumbY = progress * (viewportH - thumbH)
            drawRoundRect(
              color = thumbColor,
              topLeft = Offset(0f, thumbY),
              size = Size(size.width, thumbH),
              cornerRadius = CornerRadius(size.width / 2f, size.width / 2f),
            )
          }
        }
      }

      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f))

      // Vertical autocomplete list (strictly hidden when empty/idle — no "Popular Tags").
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
      ) {
        if (activeToken != null) {
          if (suggestions.isEmpty() && state.hasQueriedSuggestions) {
            Text(
              text = "No matching tags for \"${activeToken.raw}\"",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            )
          } else {
            LazyColumn(
              modifier = Modifier.fillMaxSize(),
              contentPadding = PaddingValues(vertical = 4.dp),
            ) {
              items(
                items = suggestions,
                key = { item ->
                  when (item) {
                    is SearchSuggestionItem.NamespacePrefix -> "ns:${item.namespace.key}"
                    is SearchSuggestionItem.Tag -> "tag:${item.item.tag.id}"
                  }
                },
              ) { item ->
                M3SuggestionRow(item = item, onClick = { state.selectSuggestion(item) })
              }
            }
          }
        } else if (value.text.isEmpty() && recentQueries.isNotEmpty()) {
          LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 4.dp),
          ) {
            item(key = "recent_header") {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "Recent",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.weight(1f),
                )
                Text(
                  text = "Clear",
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.primary,
                  modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = state::clearRecentQueries)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                )
              }
            }
            items(items = recentQueries, key = { "recent:$it" }) { query ->
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable { onSubmit(query) }
                  .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                  imageVector = Icons.Default.History,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                  text = buildHighlightedQueryString(query, palette),
                  style = MaterialTheme.typography.bodyMedium,
                  fontFamily = FontFamily.Monospace,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f),
                )
                TactileIconButton(onClick = { state.removeRecentQuery(query) }) {
                  Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Remove recent search",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                  )
                }
              }
            }
          }
        }
      }

      // Docked namespace prefix strip above IME
      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .imePadding()
          .navigationBarsPadding(),
        color = MaterialTheme.colorScheme.surfaceContainer,
      ) {
        Column(modifier = Modifier.fillMaxWidth()) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            SearchableNamespaces.forEach { ns ->
              NamespacePrefixChip(ns) { state.insertNamespace(ns) }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun EditorCircleButton(
  icon: ImageVector,
  contentDescription: String,
  containerColor: Color,
  contentColor: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  size: Dp = 44.dp,
  iconSize: Dp = 20.dp,
  shadowElevation: Dp = 0.dp,
  border: BorderStroke? = null,
) {
  val interactionSource = remember { MutableInteractionSource() }
  Surface(
    onClick = onClick,
    modifier = modifier
      .size(size)
      .pressScaleFeedback(
        interactionSource = interactionSource,
        pressedScale = 0.92f,
        pressedAlpha = if (shadowElevation > 0.dp) 1f else 0.82f,
      ),
    shape = CircleShape,
    color = containerColor,
    contentColor = contentColor,
    shadowElevation = shadowElevation,
    border = border,
    interactionSource = interactionSource,
  ) {
    Box(contentAlignment = Alignment.Center) {
      Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        modifier = Modifier.size(iconSize),
      )
    }
  }
}

@Composable
private fun NamespacePrefixChip(
  namespace: TagNamespace,
  onClick: () -> Unit,
) {
  val accent = tagAccentColor(namespace)
  val container = tagContainerColor(namespace)
  val interactionSource = remember { MutableInteractionSource() }
  val shape = RoundedCornerShape(999.dp)

  Surface(
    modifier = Modifier
      .height(32.dp)
      .pressScaleFeedback(
        interactionSource = interactionSource,
        pressedScale = 0.95f,
        pressedAlpha = 0.86f,
      )
      .clip(shape)
      .clickable(
        interactionSource = interactionSource,
        indication = LocalIndication.current,
        onClick = onClick,
      ),
    shape = shape,
    color = container,
    border = BorderStroke(0.75.dp, accent.copy(alpha = 0.45f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 11.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      Box(
        modifier = Modifier
          .size(6.dp)
          .clip(CircleShape)
          .background(accent),
      )
      Text(
        text = "${namespace.key}:",
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        color = accent,
        maxLines = 1,
        softWrap = false,
      )
    }
  }
}

@Composable
private fun StripSuggestionPill(
  item: SearchSuggestionItem,
  onClick: () -> Unit,
) {
  when (item) {
    is SearchSuggestionItem.NamespacePrefix -> {
      NamespacePrefixChip(namespace = item.namespace, onClick = onClick)
    }
    is SearchSuggestionItem.Tag -> {
      val tag = item.item.tag
      val accent = tagAccentColor(tag.namespace)
      val container = tagContainerColor(tag.namespace)
      val interactionSource = remember { MutableInteractionSource() }
      val shape = RoundedCornerShape(999.dp)

      Surface(
        modifier = Modifier
          .height(32.dp)
          .pressScaleFeedback(
            interactionSource = interactionSource,
            pressedScale = 0.95f,
            pressedAlpha = 0.86f,
          )
          .clip(shape)
          .clickable(
            interactionSource = interactionSource,
            indication = LocalIndication.current,
            onClick = onClick,
          ),
        shape = shape,
        color = container,
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.45f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 11.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = tag.name,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            maxLines = 1,
            softWrap = false,
          )
          Text(
            text = item.item.postCount.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = accent.copy(alpha = 0.72f),
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }
  }
}

@Composable
private fun RecentQueryPill(
  query: String,
  palette: SearchQueryPalette,
  onClick: () -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  val shape = RoundedCornerShape(999.dp)
  Surface(
    modifier = Modifier
      .pressScaleFeedback(
        interactionSource = interactionSource,
        pressedScale = 0.96f,
        pressedAlpha = 0.86f,
      )
      .clip(shape)
      .clickable(
        interactionSource = interactionSource,
        indication = LocalIndication.current,
        onClick = onClick,
      ),
    shape = shape,
    color = MaterialTheme.colorScheme.surfaceContainerHigh,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
        imageVector = Icons.Default.History,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(14.dp),
      )
      Text(
        text = buildHighlightedQueryString(query, palette),
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun M3SuggestionRow(
  item: SearchSuggestionItem,
  onClick: () -> Unit,
) {
  when (item) {
    is SearchSuggestionItem.NamespacePrefix -> {
      val accent = tagAccentColor(item.namespace)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 46.dp)
          .clickable(onClick = onClick)
          .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(accent),
        )
        Spacer(Modifier.width(12.dp))
        Text(
          text = "${item.namespace.key}:",
          style = MaterialTheme.typography.bodyMedium,
          fontFamily = FontFamily.Monospace,
          fontWeight = FontWeight.SemiBold,
          color = accent,
          modifier = Modifier.weight(1f),
        )
        Text(
          text = "namespace",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Icon(
          imageVector = Icons.Default.NorthWest,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(16.dp),
        )
      }
    }

    is SearchSuggestionItem.Tag -> {
      val tag = item.item.tag
      val accent = tagAccentColor(tag.namespace)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = 46.dp)
          .clickable(onClick = onClick)
          .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(accent),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = tag.displayText,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          if (item.item.matchedAlias != null) {
            Text(
              text = "alias: ${item.item.matchedAlias}",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        Spacer(Modifier.width(8.dp))
        Text(
          text = item.item.postCount.toString(),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}
