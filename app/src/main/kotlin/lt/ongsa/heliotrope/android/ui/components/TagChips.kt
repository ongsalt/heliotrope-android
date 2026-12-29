package lt.ongsa.heliotrope.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.ui.theme.tagAccentColor
import lt.ongsa.heliotrope.android.ui.theme.tagContainerColor

@Composable
fun BooruTagChip(
  tag: TagEntity,
  modifier: Modifier = Modifier,
  showNamespace: Boolean = true,
  count: Int? = null,
  onClick: (() -> Unit)? = null,
  onRemove: (() -> Unit)? = null,
) {
  val accent = tagAccentColor(tag.namespace)
  val container = tagContainerColor(tag.namespace)
  val label = if (showNamespace) tag.displayText else tag.name

  Surface(
    modifier = modifier.then(
      if (onClick != null) Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick) else Modifier,
    ),
    shape = RoundedCornerShape(999.dp),
    color = container,
    border = BorderStroke(0.75.dp, accent.copy(alpha = 0.55f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = label,
        color = accent,
        style = MaterialTheme.typography.labelMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f, fill = false),
      )
      if (count != null) {
        Spacer(Modifier.width(5.dp))
        Text(
          text = count.toString(),
          color = accent.copy(alpha = 0.75f),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = FontFamily.Monospace,
          maxLines = 1,
          softWrap = false,
        )
      }
      if (onRemove != null) {
        Spacer(Modifier.width(5.dp))
        Icon(
          imageVector = Icons.Default.Close,
          contentDescription = "Remove ${tag.displayText}",
          tint = accent,
          modifier = Modifier
            .size(15.dp)
            .clickable(onClick = onRemove),
        )
      }
    }
  }
}

@Composable
fun SearchFilterChip(
  filter: SearchFilter,
  onRemove: () -> Unit,
) {
  when (filter) {
    is SearchFilter.ByTag -> BooruTagChip(tag = filter.tag, onRemove = onRemove)
    is SearchFilter.ByTerm -> {
      val accent = if (filter.namespace != null) {
        tagAccentColor(filter.namespace)
      } else {
        MaterialTheme.colorScheme.secondary
      }
      val container = if (filter.namespace != null) {
        tagContainerColor(filter.namespace)
      } else {
        MaterialTheme.colorScheme.secondaryContainer
      }
      Surface(
        shape = RoundedCornerShape(999.dp),
        color = container,
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.55f)),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = filter.displayText,
            color = accent,
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Spacer(Modifier.width(5.dp))
          Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Remove ${filter.displayText}",
            tint = accent,
            modifier = Modifier
              .size(15.dp)
              .clickable(onClick = onRemove),
          )
        }
      }
    }
  }
}

@Composable
fun TagSuggestionsDropdown(
  suggestions: List<TagWithCount>,
  onSelect: (TagEntity) -> Unit,
  modifier: Modifier = Modifier,
  maxHeight: Dp = 220.dp,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(10.dp),
    color = MaterialTheme.colorScheme.surface,
    tonalElevation = 6.dp,
    shadowElevation = 8.dp,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = maxHeight)
        .verticalScroll(rememberScrollState()),
    ) {
      Text(
        text = "Suggested tags",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
      )
      HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
      suggestions.forEachIndexed { idx, item ->
        val accent = tagAccentColor(item.tag.namespace)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { onSelect(item.tag) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier = Modifier
              .size(8.dp)
              .clip(CircleShape)
              .background(accent),
          )
          Spacer(Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = item.tag.displayText,
              style = MaterialTheme.typography.bodyMedium,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            if (item.matchedAlias != null) {
              Text(
                text = "alias: ${item.matchedAlias}",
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
            text = item.postCount.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(Modifier.width(8.dp))
          Icon(
            imageVector = Icons.Default.Add,
            contentDescription = "Add ${item.tag.displayText}",
            tint = accent,
            modifier = Modifier.size(16.dp),
          )
        }
        if (idx < suggestions.lastIndex) {
          HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
        }
      }
    }
  }
}

class AboveOrBelowFieldPositionProvider(
  private val gapPx: Int,
  private val statusBarTopPx: Int,
  private val imeBottomPx: Int,
) : PopupPositionProvider {
  override fun calculatePosition(
    anchorBounds: IntRect,
    windowSize: IntSize,
    layoutDirection: LayoutDirection,
    popupContentSize: IntSize,
  ): IntOffset {
    val usableBottom = (windowSize.height - imeBottomPx).coerceAtLeast(statusBarTopPx)
    val spaceBelow = (usableBottom - anchorBounds.bottom - gapPx).coerceAtLeast(0)
    val spaceAbove = (anchorBounds.top - statusBarTopPx - gapPx).coerceAtLeast(0)

    val y = when {
      spaceBelow >= popupContentSize.height -> anchorBounds.bottom + gapPx
      spaceAbove >= spaceBelow -> (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(statusBarTopPx)
      else -> (usableBottom - popupContentSize.height).coerceAtLeast(statusBarTopPx)
    }
    val x = anchorBounds.left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
    return IntOffset(x, y)
  }
}

fun Modifier.dashedPillBorder(
  color: Color,
  strokeWidth: Dp = 0.75.dp,
  dashLength: Dp = 4.dp,
  gapLength: Dp = 3.dp,
): Modifier = drawWithContent {
  drawContent()
  val strokePx = strokeWidth.toPx()
  val halfStroke = strokePx / 2f
  val radius = (size.height - strokePx).coerceAtLeast(0f) / 2f
  drawRoundRect(
    color = color,
    topLeft = Offset(halfStroke, halfStroke),
    size = Size(
      (size.width - strokePx).coerceAtLeast(0f),
      (size.height - strokePx).coerceAtLeast(0f),
    ),
    cornerRadius = CornerRadius(radius, radius),
    style = Stroke(
      width = strokePx,
      pathEffect = PathEffect.dashPathEffect(
        floatArrayOf(dashLength.toPx(), gapLength.toPx()),
        0f,
      ),
    ),
  )
}
