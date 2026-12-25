package lt.ongsa.heliotrope.android.ui.importer

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.detectMimeFromBytes
import lt.ongsa.heliotrope.android.domain.util.extensionForMime
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.probeImageDimensions
import lt.ongsa.heliotrope.android.domain.util.sha256Hex

data class IncomingSharePayload(
  val id: Long = System.nanoTime(),
  val imageUris: List<Uri> = emptyList(),
  val sharedText: String? = null,
)

data class StagedImage(
  val id: String,
  val localFile: File,
  val sha256: String,
  val mimeType: String,
  val ext: String,
  val width: Int,
  val height: Int,
  val fileSize: Long,
  val originalFilename: String?,
  val alreadyInVault: Boolean,
  val selected: Boolean = true,
  val originLabel: String? = null,
  val importMethod: String? = null,
)

fun parseIncomingShareIntent(intent: Intent?): IncomingSharePayload? {
  if (intent == null) return null
  val action = intent.action ?: return null
  val type = intent.type.orEmpty()

  return when {
    action == Intent.ACTION_SEND && type.startsWith("image/") -> {
      val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
      if (uri != null) IncomingSharePayload(imageUris = listOf(uri)) else null
    }

    action == Intent.ACTION_SEND_MULTIPLE && type.startsWith("image/") -> {
      val uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
      if (uris.isNotEmpty()) IncomingSharePayload(imageUris = uris) else null
    }

    action == Intent.ACTION_SEND && type == "text/plain" -> {
      val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
      if (text != null) IncomingSharePayload(sharedText = text) else null
    }

    else -> null
  }
}

suspend fun stageContentUriToTempFile(
  context: Context,
  uri: Uri,
  stagingDir: File,
  importMethod: String? = null,
  alreadyInVaultCheck: suspend (String) -> Boolean,
): StagedImage? = withContext(Dispatchers.IO) {
  runCatching {
    stagingDir.mkdirs()
    val origName = queryDisplayName(context, uri)
    val mimeFromResolver = context.contentResolver.getType(uri)
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
      ?: return@withContext null

    stageBytesToTempFile(
      bytes = bytes,
      stagingDir = stagingDir,
      mimeTypeHint = mimeFromResolver,
      originalFilename = origName,
      originLabel = origName,
      importMethod = importMethod,
      alreadyInVaultCheck = alreadyInVaultCheck,
    )
  }.getOrNull()
}

suspend fun stageFileInPlace(
  file: File,
  mimeTypeHint: String?,
  originalFilename: String?,
  originLabel: String?,
  importMethod: String? = null,
  alreadyInVaultCheck: suspend (String) -> Boolean,
): StagedImage? = withContext(Dispatchers.IO) {
  runCatching {
    val bytes = file.readBytes()
    val sha = sha256Hex(bytes)
    val mime = detectMimeFromBytes(bytes) ?: mimeTypeHint ?: "image/jpeg"
    val ext = extensionForMime(mime, originalFilename ?: file.name)
    val dims = probeDimensionsWithAndroidFallback(bytes, file)
    val exists = alreadyInVaultCheck(sha)

    StagedImage(
      id = nextUlid(),
      localFile = file,
      sha256 = sha,
      mimeType = mime,
      ext = ext,
      width = dims.width,
      height = dims.height,
      fileSize = file.length(),
      originalFilename = originalFilename,
      alreadyInVault = exists,
      selected = true,
      originLabel = originLabel,
      importMethod = importMethod,
    )
  }.getOrNull()
}

private suspend fun stageBytesToTempFile(
  bytes: ByteArray,
  stagingDir: File,
  mimeTypeHint: String?,
  originalFilename: String?,
  originLabel: String?,
  importMethod: String? = null,
  alreadyInVaultCheck: suspend (String) -> Boolean,
): StagedImage {
  val sha = sha256Hex(bytes)
  val mime = detectMimeFromBytes(bytes) ?: mimeTypeHint ?: "image/jpeg"
  val ext = extensionForMime(mime, originalFilename)
  val tempFile = File(stagingDir, "${nextUlid()}_${sha.take(12)}.$ext")
  tempFile.writeBytes(bytes)
  val dims = probeDimensionsWithAndroidFallback(bytes, tempFile)
  val exists = alreadyInVaultCheck(sha)

  return StagedImage(
    id = nextUlid(),
    localFile = tempFile,
    sha256 = sha,
    mimeType = mime,
    ext = ext,
    width = dims.width,
    height = dims.height,
    fileSize = bytes.size.toLong(),
    originalFilename = originalFilename,
    alreadyInVault = exists,
    selected = true,
    originLabel = originLabel,
    importMethod = importMethod,
  )
}

private fun probeDimensionsWithAndroidFallback(bytes: ByteArray, file: File): ImageDimensions {
  probeImageDimensions(bytes)?.let { return it }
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
