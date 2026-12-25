package lt.ongsa.heliotrope.android.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timestampFormatter: DateTimeFormatter =
  DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US).withZone(ZoneId.systemDefault())

fun formatByteSize(bytes: Long): String {
  if (bytes < 1024L) return "$bytes B"
  val kb = bytes / 1024.0
  if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
  val mb = kb / 1024.0
  if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
  return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

fun formatTimestamp(millis: Long): String =
  if (millis <= 0L) "-" else timestampFormatter.format(Instant.ofEpochMilli(millis))

fun formatImportMethod(raw: String): String = when {
  raw == "photo_picker" -> "Photo Picker"
  raw == "raw_files" -> "Raw Files"
  raw == "share_image" -> "Share Sheet (Image)"
  raw.startsWith("share_url:") -> "Share URL (${raw.removePrefix("share_url:")})"
  raw.startsWith("remote:") -> "Remote Fetch (${raw.removePrefix("remote:")})"
  else -> raw
}

fun copyToClipboard(context: Context, label: String, text: String) {
  val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
  cm.setPrimaryClip(ClipData.newPlainText(label, text))
  Toast.makeText(context, "Copied $label", Toast.LENGTH_SHORT).show()
}

fun openUrlInBrowser(context: Context, url: String) {
  runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
  }.onFailure {
    Toast.makeText(context, "Cannot open URL", Toast.LENGTH_SHORT).show()
  }
}

fun shareVaultImage(context: Context, file: File, mimeType: String) {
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
