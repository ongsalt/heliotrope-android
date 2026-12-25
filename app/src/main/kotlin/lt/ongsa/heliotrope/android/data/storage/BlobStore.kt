package lt.ongsa.heliotrope.android.data.storage

import java.io.File
import java.io.InputStream
import lt.ongsa.heliotrope.android.domain.util.ImageDimensions
import lt.ongsa.heliotrope.android.domain.util.detectMimeFromBytes
import lt.ongsa.heliotrope.android.domain.util.extensionForMime
import lt.ongsa.heliotrope.android.domain.util.mimeForExtension
import lt.ongsa.heliotrope.android.domain.util.probeImageDimensions
import lt.ongsa.heliotrope.android.domain.util.sha256Hex

data class StoredBlob(
  val sha256: String,
  val mimeType: String,
  val extension: String,
  val width: Int,
  val height: Int,
  val fileSize: Long,
  val file: File,
  val wasAlreadyStored: Boolean,
)

/**
 * Immutable content-addressed blob store at `<vaultRoot>/media/<sha256[0..1]>/<sha256>.<ext>`.
 * Stored inside app-private `filesDir` so Android's MediaStore / Gallery never indexes vault files.
 */
class BlobStore(private val mediaRoot: File) {

  fun mediaFileFor(sha256: String, extension: String): File {
    val cleanSha = sha256.lowercase()
    val cleanExt = extension.lowercase().trimStart('.')
    return File(File(mediaRoot, cleanSha.take(2)), "$cleanSha.$cleanExt")
  }

  fun findExistingBlob(sha256: String): File? {
    val cleanSha = sha256.lowercase()
    val bucket = File(mediaRoot, cleanSha.take(2))
    if (!bucket.exists()) return null
    return bucket.listFiles()?.firstOrNull { it.isFile && it.name.startsWith("$cleanSha.") }
  }

  fun storeBytes(
    bytes: ByteArray,
    mimeTypeHint: String? = null,
    originalFilename: String? = null,
    dimensionsHint: ImageDimensions? = null,
  ): StoredBlob {
    val sha = sha256Hex(bytes)
    val detectedMime = detectMimeFromBytes(bytes)
    val resolvedMime = detectedMime ?: mimeTypeHint ?: mimeForExtension(
      extensionForMime(null, originalFilename),
    )
    val ext = extensionForMime(resolvedMime, originalFilename)
    val dims = probeImageDimensions(bytes) ?: dimensionsHint ?: ImageDimensions(0, 0)

    val target = mediaFileFor(sha, ext)
    val existing = findExistingBlob(sha)
    if (existing != null && existing.exists() && existing.length() == bytes.size.toLong()) {
      return StoredBlob(
        sha256 = sha,
        mimeType = resolvedMime,
        extension = existing.extension.ifBlank { ext },
        width = dims.width,
        height = dims.height,
        fileSize = existing.length(),
        file = existing,
        wasAlreadyStored = true,
      )
    }

    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "$sha.$ext.tmp")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(target)) {
      tmp.copyTo(target, overwrite = true)
      tmp.delete()
    }

    return StoredBlob(
      sha256 = sha,
      mimeType = resolvedMime,
      extension = ext,
      width = dims.width,
      height = dims.height,
      fileSize = target.length(),
      file = target,
      wasAlreadyStored = false,
    )
  }

  fun storeFile(
    sourceFile: File,
    mimeTypeHint: String? = null,
    originalFilename: String? = null,
    dimensionsHint: ImageDimensions? = null,
  ): StoredBlob {
    val bytes = sourceFile.readBytes()
    return storeBytes(
      bytes = bytes,
      mimeTypeHint = mimeTypeHint,
      originalFilename = originalFilename ?: sourceFile.name,
      dimensionsHint = dimensionsHint,
    )
  }

  /**
   * Stores an imported media blob after verifying its bytes match [expectedSha256].
   * Returns true if newly written, false if already present, or throws if hash mismatches.
   */
  fun storeVerifiedBlob(expectedSha256: String, extension: String, input: InputStream): Boolean {
    val cleanSha = expectedSha256.lowercase()
    val bytes = input.readBytes()
    val actualSha = sha256Hex(bytes)
    require(actualSha == cleanSha) {
      "SHA-256 mismatch for imported blob: expected $cleanSha, got $actualSha"
    }

    val existing = findExistingBlob(cleanSha)
    if (existing != null && existing.exists() && existing.length() == bytes.size.toLong()) {
      return false
    }

    val target = mediaFileFor(cleanSha, extension)
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "$cleanSha.$extension.tmp")
    tmp.writeBytes(bytes)
    if (!tmp.renameTo(target)) {
      tmp.copyTo(target, overwrite = true)
      tmp.delete()
    }
    return true
  }

  fun deleteBlob(sha256: String, extension: String? = null) {
    if (extension != null) {
      val f = mediaFileFor(sha256, extension)
      if (f.exists()) f.delete()
    }
    findExistingBlob(sha256)?.delete()
  }
}
