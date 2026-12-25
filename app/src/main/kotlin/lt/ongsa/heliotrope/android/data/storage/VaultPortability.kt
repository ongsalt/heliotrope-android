package lt.ongsa.heliotrope.android.data.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lt.ongsa.heliotrope.android.data.index.VaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.oplog.VaultOp
import lt.ongsa.heliotrope.android.data.oplog.VaultOpType
import lt.ongsa.heliotrope.android.data.oplog.decodeOpLine
import lt.ongsa.heliotrope.android.data.oplog.decodeSnapshot
import lt.ongsa.heliotrope.android.data.oplog.encodeManifest
import lt.ongsa.heliotrope.android.data.oplog.encodeSnapshot
import lt.ongsa.heliotrope.android.data.oplog.snapshotFromVault
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.util.legacyTagId
import lt.ongsa.heliotrope.android.domain.util.nextUlid
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName

data class ExportSummary(
  val postCount: Int,
  val mediaFilesWritten: Int,
  val opLogFilesWritten: Int,
)

data class ImportSummary(
  val blobsAdded: Int,
  val blobsSkippedDuplicate: Int,
  val blobsCorrupted: Int,
  val opsMerged: Int,
  val totalPostsAfterImport: Int,
)

/**
 * Pure JVM export/import engine supporting both `.zip` archives and plain directories.
 * Portable format includes:
 *   - `vault.json`    (format version & device metadata)
 *   - `snapshot.json` (flat human-readable snapshot for easy migration to any toolkit)
 *   - `ops/<deviceId>.jsonl` (full CRDT append-only op-logs for conflict-free merging)
 *   - `media/<aa>/<sha256>.<ext>` (content-addressed blobs for active posts)
 */
class VaultPortability(
  private val opLogStore: OpLogStore,
  private val blobStore: BlobStore,
  private val index: VaultIndex,
) {
  fun exportToZip(output: OutputStream, nowMillis: Long = System.currentTimeMillis()): ExportSummary {
    val manifest = opLogStore.ensureInitialized(nowMillis).copy(exportedAt = nowMillis)
    val posts = index.getAllActivePostsForExport()
    val allTags = index.getAllActiveTagsForExport()
    val snapshot = snapshotFromVault(manifest.deviceId, nowMillis, allTags, posts)
    val opFiles = opLogStore.listOpLogFiles()

    var mediaWritten = 0
    ZipOutputStream(BufferedOutputStream(output)).use { zos ->
      zos.setLevel(Deflater.DEFAULT_COMPRESSION)

      writeZipTextEntry(
        zos,
        "vault.json",
        encodeManifest(manifest),
      )
      writeZipTextEntry(
        zos,
        "snapshot.json",
        encodeSnapshot(snapshot),
      )

      for (opFile in opFiles) {
        writeZipFileEntry(zos, "ops/${opFile.name}", opFile)
      }

      // Already-compressed image formats store fastest without re-compressing.
      zos.setLevel(Deflater.NO_COMPRESSION)
      val seenPaths = HashSet<String>()
      for (post in posts) {
        val file = blobStore.mediaFileFor(post.sha256, post.extension)
        if (file.exists() && seenPaths.add(post.mediaRelativePath)) {
          writeZipFileEntry(zos, post.mediaRelativePath, file)
          mediaWritten++
        }
      }
    }

    return ExportSummary(
      postCount = posts.size,
      mediaFilesWritten = mediaWritten,
      opLogFilesWritten = opFiles.size,
    )
  }

  fun exportToDirectory(targetDir: File, nowMillis: Long = System.currentTimeMillis()): ExportSummary {
    targetDir.mkdirs()
    val manifest = opLogStore.ensureInitialized(nowMillis).copy(exportedAt = nowMillis)
    val posts = index.getAllActivePostsForExport()
    val allTags = index.getAllActiveTagsForExport()
    val snapshot = snapshotFromVault(manifest.deviceId, nowMillis, allTags, posts)
    val opFiles = opLogStore.listOpLogFiles()

    File(targetDir, "vault.json").writeText(
      encodeManifest(manifest),
      Charsets.UTF_8,
    )
    File(targetDir, "snapshot.json").writeText(
      encodeSnapshot(snapshot),
      Charsets.UTF_8,
    )

    val opsOut = File(targetDir, "ops").apply { mkdirs() }
    for (opFile in opFiles) {
      opFile.copyTo(File(opsOut, opFile.name), overwrite = true)
    }

    var mediaWritten = 0
    for (post in posts) {
      val src = blobStore.mediaFileFor(post.sha256, post.extension)
      if (src.exists()) {
        val dst = File(targetDir, post.mediaRelativePath)
        dst.parentFile?.mkdirs()
        if (!dst.exists() || dst.length() != src.length()) {
          src.copyTo(dst, overwrite = true)
        }
        mediaWritten++
      }
    }

    return ExportSummary(
      postCount = posts.size,
      mediaFilesWritten = mediaWritten,
      opLogFilesWritten = opFiles.size,
    )
  }

  fun importFromZip(input: InputStream, nowMillis: Long = System.currentTimeMillis()): ImportSummary {
    opLogStore.ensureInitialized(nowMillis)
    val incomingOps = ArrayList<VaultOp>()
    var snapshotJsonText: String? = null
    var blobsAdded = 0
    var blobsSkipped = 0
    var blobsCorrupted = 0

    ZipInputStream(BufferedInputStream(input)).use { zis ->
      while (true) {
        val entry = zis.nextEntry ?: break
        if (entry.isDirectory) {
          zis.closeEntry()
          continue
        }
        val name = entry.name.trimStart('/')
        when {
          name.startsWith("media/") -> {
            val parsed = parseMediaRelativePath(name)
            if (parsed != null) {
              val (sha, ext) = parsed
              val bytes = zis.readBytes()
              runCatching {
                val added = blobStore.storeVerifiedBlob(sha, ext, ByteArrayInputStream(bytes))
                if (added) blobsAdded++ else blobsSkipped++
              }.onFailure {
                blobsCorrupted++
              }
            }
          }

          name.startsWith("ops/") && name.endsWith(".jsonl") -> {
            val text = zis.readBytes().toString(Charsets.UTF_8)
            parseOpsText(text, incomingOps)
          }

          name == "snapshot.json" -> {
            snapshotJsonText = zis.readBytes().toString(Charsets.UTF_8)
          }
        }
        zis.closeEntry()
      }
    }

    return finalizeImport(incomingOps, snapshotJsonText, blobsAdded, blobsSkipped, blobsCorrupted, nowMillis)
  }

  fun importFromDirectory(sourceDir: File, nowMillis: Long = System.currentTimeMillis()): ImportSummary {
    opLogStore.ensureInitialized(nowMillis)
    val incomingOps = ArrayList<VaultOp>()
    var blobsAdded = 0
    var blobsSkipped = 0
    var blobsCorrupted = 0

    val mediaDir = File(sourceDir, "media")
    if (mediaDir.exists()) {
      mediaDir.walkTopDown().filter { it.isFile }.forEach { file ->
        val rel = file.relativeTo(sourceDir).invariantSeparatorsPath
        val parsed = parseMediaRelativePath(rel)
        if (parsed != null) {
          val (sha, ext) = parsed
          runCatching {
            file.inputStream().use { stream ->
              val added = blobStore.storeVerifiedBlob(sha, ext, stream)
              if (added) blobsAdded++ else blobsSkipped++
            }
          }.onFailure {
            blobsCorrupted++
          }
        }
      }
    }

    val opsDir = File(sourceDir, "ops")
    if (opsDir.exists()) {
      opsDir.listFiles { f -> f.isFile && f.name.endsWith(".jsonl") }
        ?.sortedBy { it.name }
        ?.forEach { file ->
          parseOpsText(file.readText(Charsets.UTF_8), incomingOps)
        }
    }

    val snapshotFile = File(sourceDir, "snapshot.json")
    val snapshotText = if (snapshotFile.exists()) snapshotFile.readText(Charsets.UTF_8) else null

    return finalizeImport(incomingOps, snapshotText, blobsAdded, blobsSkipped, blobsCorrupted, nowMillis)
  }

  internal fun finalizeImport(
    incomingOps: List<VaultOp>,
    snapshotJsonText: String?,
    blobsAdded: Int,
    blobsSkipped: Int,
    blobsCorrupted: Int,
    nowMillis: Long,
  ): ImportSummary {
    val opsToMerge =
      if (incomingOps.isNotEmpty()) {
        incomingOps
      } else if (!snapshotJsonText.isNullOrBlank()) {
        synthesizeOpsFromSnapshot(snapshotJsonText, nowMillis)
      } else {
        emptyList()
      }

    val newlyMerged = opLogStore.mergeExternalOps(opsToMerge)
    if (newlyMerged.isNotEmpty()) {
      val sorted = newlyMerged.sortedWith(compareBy<VaultOp>({ it.ts }, { it.opId }))
      index.applyOps(sorted)
    }

    val stats = index.getStats(opLogStore.deviceId())
    return ImportSummary(
      blobsAdded = blobsAdded,
      blobsSkippedDuplicate = blobsSkipped,
      blobsCorrupted = blobsCorrupted,
      opsMerged = newlyMerged.size,
      totalPostsAfterImport = stats.postCount,
    )
  }

  private fun synthesizeOpsFromSnapshot(snapshotText: String, nowMillis: Long): List<VaultOp> {
    val snapshot = runCatching { decodeSnapshot(snapshotText) }.getOrNull() ?: return emptyList()

    val origin = snapshot.deviceId.ifBlank { "snapshot_import" }
    val out = ArrayList<VaultOp>()
    val declaredTagIds = HashSet<String>()

    // Restore first-class tag entities and aliases (v2 snapshots)
    for (t in snapshot.tags) {
      declaredTagIds.add(t.id)
      out.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = snapshot.exportedAt,
          deviceId = origin,
          type = VaultOpType.TAG_UPSERT,
          tagId = t.id,
          tagNamespace = t.namespace,
          tagName = t.name,
          createdAt = snapshot.exportedAt,
        ),
      )
      for (alias in t.aliases) {
        out.add(
          VaultOp(
            opId = nextUlid(nowMillis),
            ts = snapshot.exportedAt,
            deviceId = origin,
            type = VaultOpType.TAG_ALIAS_ADD,
            tagId = t.id,
            alias = alias,
          ),
        )
      }
    }

    for (p in snapshot.posts) {
      val ts = p.updatedAt.coerceAtLeast(p.createdAt)
      out.add(
        VaultOp(
          opId = nextUlid(nowMillis),
          ts = ts,
          deviceId = origin,
          type = VaultOpType.POST_UPSERT,
          postSha256 = p.sha256,
          mimeType = p.mimeType,
          ext = p.ext,
          width = p.width,
          height = p.height,
          fileSize = p.fileSize,
          originalFilename = p.originalFilename,
          importMethod = p.importMethod,
          createdAt = p.createdAt,
        ),
      )
      if (!p.note.isNullOrBlank()) {
        out.add(
          VaultOp(
            opId = nextUlid(nowMillis),
            ts = ts,
            deviceId = origin,
            type = VaultOpType.POST_SET_NOTE,
            postSha256 = p.sha256,
            note = p.note,
          ),
        )
      }
      for (t in p.tags) {
        val ns = TagNamespace.fromExactKey(t.namespace)
        val norm = normalizeTagName(t.name)
        val tid = t.id ?: legacyTagId(ns, norm)
        if (declaredTagIds.add(tid)) {
          out.add(
            VaultOp(
              opId = nextUlid(nowMillis),
              ts = ts,
              deviceId = origin,
              type = VaultOpType.TAG_UPSERT,
              tagId = tid,
              tagNamespace = ns.key,
              tagName = norm,
              createdAt = ts,
            ),
          )
        }
        out.add(
          VaultOp(
            opId = nextUlid(nowMillis),
            ts = ts,
            deviceId = origin,
            type = VaultOpType.POST_TAG_ADD,
            postSha256 = p.sha256,
            tagId = tid,
            tagNamespace = ns.key,
            tagName = norm,
          ),
        )
      }
      for (src in p.sources) {
        out.add(
          VaultOp(
            opId = nextUlid(nowMillis),
            ts = ts,
            deviceId = origin,
            type = VaultOpType.POST_SOURCE_ADD,
            postSha256 = p.sha256,
            sourceUrl = src,
          ),
        )
      }
    }
    return out
  }

  internal fun parseOpsText(text: String, out: MutableList<VaultOp>) {
    text.lineSequence().forEach { raw ->
      val line = raw.trim()
      if (line.isNotEmpty()) {
        runCatching { decodeOpLine(line) }.getOrNull()?.let { out.add(it) }
      }
    }
  }

  internal fun parseMediaRelativePath(relPath: String): Pair<String, String>? {
    val fileName = relPath.substringAfterLast('/')
    val dot = fileName.lastIndexOf('.')
    if (dot != 64 || dot >= fileName.lastIndex) return null
    val sha = fileName.substring(0, 64).lowercase()
    if (!sha.all { it in '0'..'9' || it in 'a'..'f' }) return null
    val ext = fileName.substring(dot + 1).lowercase()
    return sha to ext
  }

  private fun writeZipTextEntry(zos: ZipOutputStream, path: String, content: String) {
    zos.putNextEntry(ZipEntry(path))
    zos.write(content.toByteArray(Charsets.UTF_8))
    zos.closeEntry()
  }

  private fun writeZipFileEntry(zos: ZipOutputStream, path: String, file: File) {
    zos.putNextEntry(ZipEntry(path))
    file.inputStream().use { it.copyTo(zos) }
    zos.closeEntry()
  }
}

/**
 * Android Storage Access Framework (SAF) bridge for exporting/importing `.zip` files and folder trees.
 */
class SafPortabilityBridge(
  private val context: Context,
  private val opLogStore: OpLogStore,
  private val blobStore: BlobStore,
  private val index: VaultIndex,
  private val portability: VaultPortability,
) {
  suspend fun exportZipToUri(uri: Uri): ExportSummary = withContext(Dispatchers.IO) {
    context.contentResolver.openOutputStream(uri)?.use { out ->
      portability.exportToZip(out)
    } ?: error("Cannot open output stream for $uri")
  }

  suspend fun importZipFromUri(uri: Uri): ImportSummary = withContext(Dispatchers.IO) {
    context.contentResolver.openInputStream(uri)?.use { input ->
      portability.importFromZip(input)
    } ?: error("Cannot open input stream for $uri")
  }

  suspend fun exportFolderToTreeUri(treeUri: Uri): ExportSummary = withContext(Dispatchers.IO) {
    val root = DocumentFile.fromTreeUri(context, treeUri) ?: error("Invalid SAF directory URI")
    val now = System.currentTimeMillis()
    val manifest = opLogStore.ensureInitialized(now).copy(exportedAt = now)
    val posts = index.getAllActivePostsForExport()
    val allTags = index.getAllActiveTagsForExport()
    val snapshot = snapshotFromVault(manifest.deviceId, now, allTags, posts)
    val opFiles = opLogStore.listOpLogFiles()

    writeDocText(root, "vault.json", "application/json", encodeManifest(manifest))
    writeDocText(root, "snapshot.json", "application/json", encodeSnapshot(snapshot))

    val opsDirDoc = findOrCreateSubdir(root, "ops")
    for (opFile in opFiles) {
      writeDocFile(opsDirDoc, opFile.name, "application/x-ndjson", opFile)
    }

    val mediaDirDoc = findOrCreateSubdir(root, "media")
    val bucketCache = HashMap<String, DocumentFile>()
    var mediaWritten = 0
    for (post in posts) {
      val src = blobStore.mediaFileFor(post.sha256, post.extension)
      if (!src.exists()) continue
      val bucketName = post.sha256.take(2)
      val bucketDoc = bucketCache.getOrPut(bucketName) { findOrCreateSubdir(mediaDirDoc, bucketName) }
      val fileName = "${post.sha256}.${post.extension}"
      val existing = bucketDoc.findFile(fileName)
      if (existing == null || existing.length() != src.length()) {
        writeDocFile(bucketDoc, fileName, post.mimeType, src)
      }
      mediaWritten++
    }

    ExportSummary(
      postCount = posts.size,
      mediaFilesWritten = mediaWritten,
      opLogFilesWritten = opFiles.size,
    )
  }

  suspend fun importFolderFromTreeUri(treeUri: Uri): ImportSummary = withContext(Dispatchers.IO) {
    val root = DocumentFile.fromTreeUri(context, treeUri) ?: error("Invalid SAF directory URI")
    val now = System.currentTimeMillis()
    opLogStore.ensureInitialized(now)

    val incomingOps = ArrayList<VaultOp>()
    var blobsAdded = 0
    var blobsSkipped = 0
    var blobsCorrupted = 0

    val mediaDoc = root.findFile("media")
    if (mediaDoc != null && mediaDoc.isDirectory) {
      for (bucket in mediaDoc.listFiles()) {
        if (!bucket.isDirectory) continue
        for (doc in bucket.listFiles()) {
          if (!doc.isFile) continue
          val name = doc.name ?: continue
          val parsed = portability.parseMediaRelativePath("media/${bucket.name}/$name") ?: continue
          val (sha, ext) = parsed
          runCatching {
            context.contentResolver.openInputStream(doc.uri)?.use { stream ->
              val added = blobStore.storeVerifiedBlob(sha, ext, stream)
              if (added) blobsAdded++ else blobsSkipped++
            }
          }.onFailure {
            blobsCorrupted++
          }
        }
      }
    }

    val opsDoc = root.findFile("ops")
    if (opsDoc != null && opsDoc.isDirectory) {
      opsDoc.listFiles()
        .filter { it.isFile && (it.name?.endsWith(".jsonl") == true) }
        .sortedBy { it.name }
        .forEach { doc ->
          context.contentResolver.openInputStream(doc.uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            portability.parseOpsText(reader.readText(), incomingOps)
          }
        }
    }

    val snapshotText = root.findFile("snapshot.json")?.let { doc ->
      context.contentResolver.openInputStream(doc.uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
    }

    portability.finalizeImport(incomingOps, snapshotText, blobsAdded, blobsSkipped, blobsCorrupted, now)
  }

  private fun findOrCreateSubdir(parent: DocumentFile, name: String): DocumentFile =
    parent.findFile(name)?.takeIf { it.isDirectory }
      ?: parent.createDirectory(name)
      ?: error("Failed to create SAF directory $name")

  private fun writeDocText(parent: DocumentFile, name: String, mime: String, text: String) {
    parent.findFile(name)?.delete()
    val doc = parent.createFile(mime, name) ?: error("Failed to create SAF file $name")
    context.contentResolver.openOutputStream(doc.uri, "wt")?.use { out ->
      out.write(text.toByteArray(Charsets.UTF_8))
    } ?: error("Failed to open output stream for $name")
  }

  private fun writeDocFile(parent: DocumentFile, name: String, mime: String, src: File) {
    parent.findFile(name)?.delete()
    val doc = parent.createFile(mime, name) ?: error("Failed to create SAF file $name")
    context.contentResolver.openOutputStream(doc.uri, "w")?.use { out ->
      src.inputStream().use { input -> input.copyTo(out) }
    } ?: error("Failed to open output stream for $name")
  }
}
