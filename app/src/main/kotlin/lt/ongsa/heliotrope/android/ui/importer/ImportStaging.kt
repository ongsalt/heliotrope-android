package lt.ongsa.heliotrope.android.ui.importer

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.detectMimeFromBytes
import lt.ongsa.heliotrope.android.domain.util.extensionForMime
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.probeImageDimensions

private const val STREAM_BUFFER_BYTES = 16 * 1024
private const val HEADER_SNIFF_LIMIT_BYTES = 64 * 1024

data class IncomingSharePayload(
  val id: Long = System.nanoTime(),
  val imageUris: List<Uri> = emptyList(),
  val sharedText: String? = null,
)

/**
 * Parses `ACTION_SEND` / `ACTION_SEND_MULTIPLE` share intents.
 * Preserves optional `Intent.EXTRA_TEXT` even when sharing image MIME types so URLs or captions
 * attached by browsers, X, or messaging apps are not dropped.
 */
fun parseIncomingShareIntent(intent: Intent?): IncomingSharePayload? {
  if (intent == null) return null
  val action = intent.action ?: return null
  val type = intent.type.orEmpty()
  val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }

  return when {
    action == Intent.ACTION_SEND && type.startsWith("image/") -> {
      val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
      if (uri != null) {
        IncomingSharePayload(imageUris = listOf(uri), sharedText = text)
      } else if (text != null) {
        IncomingSharePayload(sharedText = text)
      } else {
        null
      }
    }

    action == Intent.ACTION_SEND_MULTIPLE && type.startsWith("image/") -> {
      val uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
      if (uris.isNotEmpty()) {
        IncomingSharePayload(imageUris = uris, sharedText = text)
      } else if (text != null) {
        IncomingSharePayload(sharedText = text)
      } else {
        null
      }
    }

    action == Intent.ACTION_SEND && type == "text/plain" -> {
      if (text != null) IncomingSharePayload(sharedText = text) else null
    }

    else -> null
  }
}

/**
 * Streams a `content://` URI directly into [stagingDir] while computing SHA-256 and sniffing
 * header bytes in a single pass (zero full-file `ByteArray` heap allocation).
 */
suspend fun stageContentUriToItem(
  context: Context,
  uri: Uri,
  stagingDir: File,
  importMethod: String? = null,
  findExistingPost: suspend (String) -> PostDetail?,
): StagedItemState? = withContext(Dispatchers.IO) {
  runCatching {
    stagingDir.mkdirs()
    val origName = queryDisplayName(context, uri)
    val mimeFromResolver = context.contentResolver.getType(uri)
    val partFile = File(stagingDir, "${nextUlid()}.part")

    val digest = MessageDigest.getInstance("SHA-256")
    val headerBuf = ByteArrayOutputStream(minOf(HEADER_SNIFF_LIMIT_BYTES, 16 * 1024))
    var totalBytes = 0L

    context.contentResolver.openInputStream(uri)?.use { input ->
      partFile.outputStream().use { out ->
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        while (true) {
          val read = input.read(buf)
          if (read <= 0) break
          out.write(buf, 0, read)
          digest.update(buf, 0, read)
          totalBytes += read
          val remainingHeader = HEADER_SNIFF_LIMIT_BYTES - headerBuf.size()
          if (remainingHeader > 0) {
            headerBuf.write(buf, 0, minOf(read, remainingHeader))
          }
        }
      }
    } ?: return@withContext null

    if (totalBytes <= 0L) {
      partFile.delete()
      return@withContext null
    }

    val sha = digest.digest().joinToString("") { "%02x".format(it) }
    val headerBytes = headerBuf.toByteArray()
    val mime = detectMimeFromBytes(headerBytes) ?: mimeFromResolver ?: "image/jpeg"
    val ext = extensionForMime(mime, origName)
    val finalFile = File(stagingDir, "${nextUlid()}_${sha.take(12)}.$ext")
    if (!partFile.renameTo(finalFile)) {
      partFile.copyTo(finalFile, overwrite = true)
      partFile.delete()
    }

    val dims = probeDimensionsWithAndroidFallback(headerBytes, finalFile)
    val existing = findExistingPost(sha)
    val duplicate = existing?.let {
      DuplicateMatch(existingSha256 = sha, existingDetail = it, isExactSha = true)
    }

    StagedItemState(
      id = nextUlid(),
      media = StagedMediaState.Ready(
        localFile = finalFile,
        sha256 = sha,
        mimeType = mime,
        ext = ext,
        width = dims.width,
        height = dims.height,
        fileSize = totalBytes,
        originalFilename = origName,
      ),
      originLabel = origName,
      importMethod = importMethod,
      duplicate = duplicate,
    )
  }.getOrNull()
}

/**
 * Inspects an already-downloaded file in [file] via streaming SHA-256 + 64 KB header sniff.
 */
suspend fun stageDownloadedFileInPlace(
  file: File,
  mimeTypeHint: String?,
  originalFilename: String?,
  findExistingPost: suspend (String) -> PostDetail?,
): Pair<StagedMediaState.Ready, DuplicateMatch?>? = withContext(Dispatchers.IO) {
  runCatching {
    if (!file.exists() || file.length() <= 0L) return@withContext null
    val digest = MessageDigest.getInstance("SHA-256")
    val headerBuf = ByteArrayOutputStream(minOf(HEADER_SNIFF_LIMIT_BYTES, 16 * 1024))
    var totalBytes = 0L

    file.inputStream().use { input ->
      val buf = ByteArray(STREAM_BUFFER_BYTES)
      while (true) {
        val read = input.read(buf)
        if (read <= 0) break
        digest.update(buf, 0, read)
        totalBytes += read
        val remainingHeader = HEADER_SNIFF_LIMIT_BYTES - headerBuf.size()
        if (remainingHeader > 0) {
          headerBuf.write(buf, 0, minOf(read, remainingHeader))
        }
      }
    }

    val sha = digest.digest().joinToString("") { "%02x".format(it) }
    val headerBytes = headerBuf.toByteArray()
    val mime = detectMimeFromBytes(headerBytes) ?: mimeTypeHint ?: "image/jpeg"
    val ext = extensionForMime(mime, originalFilename ?: file.name)
    val dims = probeDimensionsWithAndroidFallback(headerBytes, file)
    val existing = findExistingPost(sha)
    val duplicate = existing?.let {
      DuplicateMatch(existingSha256 = sha, existingDetail = it, isExactSha = true)
    }

    val ready = StagedMediaState.Ready(
      localFile = file,
      sha256 = sha,
      mimeType = mime,
      ext = ext,
      width = dims.width,
      height = dims.height,
      fileSize = totalBytes,
      originalFilename = originalFilename,
    )
    ready to duplicate
  }.getOrNull()
}

private fun probeDimensionsWithAndroidFallback(headerBytes: ByteArray, file: File): ImageDimensions {
  probeImageDimensions(headerBytes)?.let { return it }
  val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(file.absolutePath, opts)
  return ImageDimensions(opts.outWidth.coerceAtLeast(0), opts.outHeight.coerceAtLeast(0))
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
  return runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
      if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
    }
  }.getOrNull()
}
