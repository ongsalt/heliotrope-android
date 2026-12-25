package lt.ongsa.heliotrope.android.data.oplog

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import lt.ongsa.heliotrope.android.domain.util.nextUlid

/**
 * Manages the portable `vault.json` manifest and per-device append-only NDJSON logs
 * under `<vaultRoot>/ops/<deviceId>.jsonl`.
 */
class OpLogStore(val vaultRoot: File) {
  val manifestFile: File = File(vaultRoot, "vault.json")
  val opsDir: File = File(vaultRoot, "ops")
  val mediaDir: File = File(vaultRoot, "media")

  private var cachedManifest: VaultManifest? = null

  @Synchronized
  fun ensureInitialized(nowMillis: Long = System.currentTimeMillis()): VaultManifest {
    cachedManifest?.let { return it }

    vaultRoot.mkdirs()
    opsDir.mkdirs()
    mediaDir.mkdirs()

    val manifest =
      if (manifestFile.exists()) {
        decodeManifest(manifestFile.readText())
      } else {
        val created = VaultManifest(
          deviceId = "dev_${nextUlid(nowMillis)}",
          createdAt = nowMillis,
        )
        writeManifestAtomically(created)
        created
      }
    cachedManifest = manifest
    return manifest
  }

  fun deviceId(): String = ensureInitialized().deviceId

  fun localLogFile(): File = File(opsDir, "${deviceId()}.jsonl")

  @Synchronized
  fun appendLocalOps(ops: List<VaultOp>) {
    if (ops.isEmpty()) return
    ensureInitialized()
    val logFile = localLogFile()
    FileOutputStream(logFile, /* append = */ true).use { fos ->
      val writer = OutputStreamWriter(fos, Charsets.UTF_8)
      for (op in ops) {
        writer.write(encodeOpLine(op))
        writer.write("\n")
      }
      writer.flush()
      fos.fd.sync()
    }
  }

  /**
   * Lists all `.jsonl` log files in deterministic name order.
   */
  fun listOpLogFiles(): List<File> {
    if (!opsDir.exists()) return emptyList()
    return opsDir.listFiles { f -> f.isFile && f.name.endsWith(".jsonl") }
      ?.sortedBy { it.name }
      ?: emptyList()
  }

  /**
   * Reads every valid operation across all device logs, sorted deterministically by (ts, opId).
   */
  fun readAllOpsSorted(): List<VaultOp> {
    val byId = LinkedHashMap<String, VaultOp>()
    for (file in listOpLogFiles()) {
      file.forEachLine(Charsets.UTF_8) { rawLine ->
        val line = rawLine.trim()
        if (line.isNotEmpty()) {
          val op = runCatching { decodeOpLine(line) }.getOrNull()
          if (op != null && !byId.containsKey(op.opId)) {
            byId[op.opId] = op
          }
        }
      }
    }
    return byId.values.sortedWith(compareBy<VaultOp>({ it.ts }, { it.opId }))
  }

  /**
   * Merges incoming ops from an external export/device into `ops/<originDeviceId>.jsonl`,
   * deduplicating against already-stored `opId`s. Returns only the newly imported ops.
   */
  @Synchronized
  fun mergeExternalOps(incomingOps: List<VaultOp>): List<VaultOp> {
    ensureInitialized()
    if (incomingOps.isEmpty()) return emptyList()

    val existingIds = HashSet<String>()
    for (file in listOpLogFiles()) {
      file.forEachLine(Charsets.UTF_8) { rawLine ->
        val line = rawLine.trim()
        if (line.isNotEmpty()) {
          runCatching { decodeOpLine(line) }.getOrNull()?.let { existingIds.add(it.opId) }
        }
      }
    }

    val freshByDevice = LinkedHashMap<String, MutableList<VaultOp>>()
    val newlyAdded = ArrayList<VaultOp>()
    for (op in incomingOps) {
      if (existingIds.add(op.opId)) {
        val safeDevice = sanitizeDeviceFilename(op.deviceId)
        freshByDevice.getOrPut(safeDevice) { ArrayList() }.add(op)
        newlyAdded.add(op)
      }
    }

    for ((safeDevice, opsForDevice) in freshByDevice) {
      val target = File(opsDir, "$safeDevice.jsonl")
      FileOutputStream(target, /* append = */ true).use { fos ->
        val writer = OutputStreamWriter(fos, Charsets.UTF_8)
        for (op in opsForDevice) {
          writer.write(encodeOpLine(op))
          writer.write("\n")
        }
        writer.flush()
        fos.fd.sync()
      }
    }
    return newlyAdded
  }

  private fun sanitizeDeviceFilename(deviceId: String): String {
    val clean = deviceId.replace(Regex("[^A-Za-z0-9_.-]"), "_")
    return clean.ifBlank { "imported_unknown" }
  }

  private fun writeManifestAtomically(manifest: VaultManifest) {
    val tmp = File(vaultRoot, "vault.json.tmp")
    tmp.writeText(encodeManifest(manifest), Charsets.UTF_8)
    if (!tmp.renameTo(manifestFile)) {
      manifestFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
      tmp.delete()
    }
  }
}
