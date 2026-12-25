package lt.ongsa.heliotrope.android.domain.util

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

data class ImageDimensions(val width: Int, val height: Int)

fun sha256Hex(bytes: ByteArray): String =
  MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun sha256Hex(file: File): String = file.inputStream().use(::sha256Hex)

fun sha256Hex(input: InputStream): String {
  val md = MessageDigest.getInstance("SHA-256")
  val buf = ByteArray(16 * 1024)
  while (true) {
    val read = input.read(buf)
    if (read <= 0) break
    md.update(buf, 0, read)
  }
  return md.digest().joinToString("") { "%02x".format(it) }
}

fun extensionForMime(mimeType: String?, fallbackFilename: String? = null): String {
  when (mimeType?.lowercase()?.substringBefore(';')?.trim()) {
    "image/png" -> return "png"
    "image/jpeg", "image/jpg" -> return "jpg"
    "image/webp" -> return "webp"
    "image/heic" -> return "heic"
    "image/heif" -> return "heif"
    "image/avif" -> return "avif"
  }
  return when (fallbackFilename?.substringAfterLast('.', "")?.lowercase().orEmpty()) {
    "png" -> "png"
    "jpg", "jpeg" -> "jpg"
    "webp" -> "webp"
    "heic" -> "heic"
    "heif" -> "heif"
    "avif" -> "avif"
    else -> "jpg"
  }
}

fun mimeForExtension(ext: String): String =
  when (ext.lowercase().trimStart('.')) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "avif" -> "image/avif"
    else -> "image/jpeg"
  }

fun detectMimeFromBytes(data: ByteArray): String? {
  if (data.size >= 8 &&
    data[0] == 0x89.toByte() &&
    data[1] == 0x50.toByte() &&
    data[2] == 0x4E.toByte() &&
    data[3] == 0x47.toByte()
  ) {
    return "image/png"
  }
  if (data.size >= 3 &&
    data[0] == 0xFF.toByte() &&
    data[1] == 0xD8.toByte() &&
    data[2] == 0xFF.toByte()
  ) {
    return "image/jpeg"
  }
  if (data.size >= 12 &&
    data[0] == 'R'.code.toByte() &&
    data[1] == 'I'.code.toByte() &&
    data[2] == 'F'.code.toByte() &&
    data[3] == 'F'.code.toByte() &&
    data[8] == 'W'.code.toByte() &&
    data[9] == 'E'.code.toByte() &&
    data[10] == 'B'.code.toByte() &&
    data[11] == 'P'.code.toByte()
  ) {
    return "image/webp"
  }
  return null
}

/**
 * Pure JVM header dimension probe for PNG, JPEG, and WebP.
 */
fun probeImageDimensions(data: ByteArray): ImageDimensions? {
  // PNG
  if (data.size >= 24 &&
    data[0] == 0x89.toByte() &&
    data[1] == 'P'.code.toByte() &&
    data[2] == 'N'.code.toByte() &&
    data[3] == 'G'.code.toByte() &&
    data[12] == 'I'.code.toByte() &&
    data[13] == 'H'.code.toByte() &&
    data[14] == 'D'.code.toByte() &&
    data[15] == 'R'.code.toByte()
  ) {
    val w = readIntBE(data, 16)
    val h = readIntBE(data, 20)
    if (w > 0 && h > 0) return ImageDimensions(w, h)
  }

  // WebP
  if (data.size >= 30 &&
    data[0] == 'R'.code.toByte() &&
    data[1] == 'I'.code.toByte() &&
    data[2] == 'F'.code.toByte() &&
    data[3] == 'F'.code.toByte() &&
    data[8] == 'W'.code.toByte() &&
    data[9] == 'E'.code.toByte() &&
    data[10] == 'B'.code.toByte() &&
    data[11] == 'P'.code.toByte()
  ) {
    when (String(data, 12, 4, Charsets.US_ASCII)) {
      "VP8X" -> {
        val w = 1 + readInt24LE(data, 24)
        val h = 1 + readInt24LE(data, 27)
        if (w > 0 && h > 0) return ImageDimensions(w, h)
      }
      "VP8 " -> {
        val w = readShortLE(data, 26) and 0x3FFF
        val h = readShortLE(data, 28) and 0x3FFF
        if (w > 0 && h > 0) return ImageDimensions(w, h)
      }
      "VP8L" -> {
        val bits = readIntLE(data, 21)
        val w = (bits and 0x3FFF) + 1
        val h = ((bits ushr 14) and 0x3FFF) + 1
        if (w > 0 && h > 0) return ImageDimensions(w, h)
      }
    }
  }

  // JPEG
  if (data.size >= 4 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()) {
    var i = 2
    val n = data.size
    while (i < n) {
      while (i < n && data[i] != 0xFF.toByte()) i++
      while (i < n && data[i] == 0xFF.toByte()) i++
      if (i >= n) break
      val marker = data[i].toInt() and 0xFF
      i++
      if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD7) continue
      if (i + 2 > n) break
      val segLen = readShortBE(data, i)
      if (segLen < 2 || i + segLen > n) break
      if (marker in jpegSofMarkers) {
        if (i + 7 <= n) {
          val h = readShortBE(data, i + 3)
          val w = readShortBE(data, i + 5)
          if (w > 0 && h > 0) return ImageDimensions(w, h)
        }
        break
      }
      i += segLen
    }
  }
  return null
}

private val jpegSofMarkers = setOf(
  0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
)

private fun readShortBE(b: ByteArray, offset: Int): Int =
  ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)

private fun readShortLE(b: ByteArray, offset: Int): Int =
  (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)

private fun readIntBE(b: ByteArray, offset: Int): Int =
  ((b[offset].toInt() and 0xFF) shl 24) or
    ((b[offset + 1].toInt() and 0xFF) shl 16) or
    ((b[offset + 2].toInt() and 0xFF) shl 8) or
    (b[offset + 3].toInt() and 0xFF)

private fun readIntLE(b: ByteArray, offset: Int): Int =
  (b[offset].toInt() and 0xFF) or
    ((b[offset + 1].toInt() and 0xFF) shl 8) or
    ((b[offset + 2].toInt() and 0xFF) shl 16) or
    ((b[offset + 3].toInt() and 0xFF) shl 24)

private fun readInt24LE(b: ByteArray, offset: Int): Int =
  (b[offset].toInt() and 0xFF) or
    ((b[offset + 1].toInt() and 0xFF) shl 8) or
    ((b[offset + 2].toInt() and 0xFF) shl 16)
