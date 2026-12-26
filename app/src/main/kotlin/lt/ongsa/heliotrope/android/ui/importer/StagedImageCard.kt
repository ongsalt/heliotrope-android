package lt.ongsa.heliotrope.android.ui.importer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import lt.ongsa.heliotrope.android.ui.components.LocalFileImage
import lt.ongsa.heliotrope.android.ui.components.formatByteSize
import lt.ongsa.heliotrope.android.ui.theme.TagMetaColor

@Composable
fun StagedImageCard(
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
        LocalFileImage(
          file = image.localFile,
          maxDimensionPx = 512,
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
