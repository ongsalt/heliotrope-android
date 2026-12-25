package lt.ongsa.heliotrope.android.domain.util

import java.security.SecureRandom

private const val CROCKFORD_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private val ulidLock = Any()
private val ulidRandom = SecureRandom()
private var lastUlidMillis: Long = -1L
private val lastUlidEntropy = ByteArray(10)

/**
 * Generates a monotonic Crockford Base32 26-char ULID for globally unique, time-ordered op IDs.
 */
fun nextUlid(nowMillis: Long = System.currentTimeMillis()): String = synchronized(ulidLock) {
  val time = nowMillis.coerceAtLeast(0L)
  if (time == lastUlidMillis) {
    incrementEntropy(lastUlidEntropy)
  } else {
    lastUlidMillis = time
    ulidRandom.nextBytes(lastUlidEntropy)
  }

  val chars = CharArray(26)
  var t = time
  for (i in 9 downTo 0) {
    chars[i] = CROCKFORD_ALPHABET[(t and 0x1FL).toInt()]
    t = t ushr 5
  }

  var buffer = 0
  var bitsLeft = 0
  var outIdx = 10
  for (b in lastUlidEntropy) {
    buffer = (buffer shl 8) or (b.toInt() and 0xFF)
    bitsLeft += 8
    while (bitsLeft >= 5 && outIdx < 26) {
      bitsLeft -= 5
      chars[outIdx++] = CROCKFORD_ALPHABET[(buffer ushr bitsLeft) and 0x1F]
    }
  }
  String(chars)
}

private fun incrementEntropy(bytes: ByteArray) {
  for (i in bytes.lastIndex downTo 0) {
    val v = (bytes[i].toInt() and 0xFF) + 1
    bytes[i] = (v and 0xFF).toByte()
    if (v <= 0xFF) return
  }
}
