package lt.ongsa.heliotrope.android.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.test.runTest
import lt.ongsa.heliotrope.android.data.index.InMemoryVaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.oplog.VaultOp
import lt.ongsa.heliotrope.android.data.oplog.VaultOpType
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.data.storage.VaultPortability
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.util.sha256Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpLogAndPortabilityTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun fakePngBytes(width: Int, height: Int, seed: Byte): ByteArray =
    ByteBuffer.allocate(28)
      .put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
      .putInt(13)
      .put("IHDR".toByteArray(Charsets.US_ASCII))
      .putInt(width)
      .putInt(height)
      .put(byteArrayOf(seed, 1, 2, 3))
      .array()

  @Test
  fun crdtReplayConvergesDeterministicallyRegardlessOfOrder() {
    val sha = sha256Hex(fakePngBytes(800, 600, 1))
    val ops = listOf(
      VaultOp("01A", 1000L, "dev_1", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 800, height = 600, fileSize = 28, createdAt = 1000L),
      VaultOp("01B", 1100L, "dev_1", VaultOpType.POST_TAG_ADD, sha, tagNamespace = "artist", tagName = "alice"),
      VaultOp("01C", 1150L, "dev_2", VaultOpType.POST_TAG_ADD, sha, tagNamespace = "general", tagName = "sky"),
      VaultOp("01D", 1200L, "dev_2", VaultOpType.POST_TAG_REMOVE, sha, tagNamespace = "artist", tagName = "alice"),
      VaultOp("01E", 1250L, "dev_1", VaultOpType.POST_SET_NOTE, sha, note = "older note"),
      VaultOp("01F", 1300L, "dev_2", VaultOpType.POST_SET_NOTE, sha, note = "winning note"),
      VaultOp("01G", 1350L, "dev_1", VaultOpType.POST_SOURCE_ADD, sha, sourceUrl = "https://x.com/alice/status/1"),
      VaultOp("01H", 1360L, "dev_2", VaultOpType.POST_SOURCE_ADD, sha, sourceUrl = "https://www.pixiv.net/artworks/99"),
    )

    val forward = InMemoryVaultIndex().apply { applyOps(ops) }
    val reversed = InMemoryVaultIndex().apply { applyOps(ops.reversed()) }

    val detailFwd = forward.getPostDetail(sha)
    val detailRev = reversed.getPostDetail(sha)

    assertNotNull(detailFwd)
    assertEquals(detailFwd, detailRev)
    assertEquals(listOf(Tag(TagNamespace.GENERAL, "sky")), detailFwd!!.tags)
    assertEquals("winning note", detailFwd.note)
    assertEquals(
      listOf("https://www.pixiv.net/artworks/99", "https://x.com/alice/status/1"),
      detailFwd.sources,
    )
  }

  @Test
  fun deleteTombstonePreventsResurrectionUntilLaterReimport() {
    val sha = sha256Hex(fakePngBytes(500, 500, 2))
    val idx = InMemoryVaultIndex()
    idx.applyOps(
      listOf(
        VaultOp("01A", 100L, "dev_1", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 500, height = 500, fileSize = 28, createdAt = 100L),
        VaultOp("01B", 200L, "dev_1", VaultOpType.POST_DELETE, sha),
        // Stale upsert from another device with older ts must NOT resurrect deleted post
        VaultOp("01C", 150L, "dev_2", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 500, height = 500, fileSize = 28, createdAt = 150L),
      ),
    )
    assertFalse(idx.hasActivePost(sha))
    assertNull(idx.getPostDetail(sha))

    // Newer explicit re-import DOES resurrect
    idx.applyOps(
      listOf(
        VaultOp("01D", 300L, "dev_1", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 500, height = 500, fileSize = 28, createdAt = 300L),
      ),
    )
    assertTrue(idx.hasActivePost(sha))
  }

  @Test
  fun zipAndSnapshotPortabilityRoundTripAndIntegrityCheck() = runTest {
    val vaultADir = tempFolder.newFolder("vaultA")
    val opLogA = OpLogStore(vaultADir)
    val blobA = BlobStore(opLogA.mediaDir)
    val indexA = InMemoryVaultIndex()
    val repoA = VaultRepository(opLogA, blobA, indexA)
    val portA = VaultPortability(opLogA, blobA, indexA)

    val imgFile1 = File(tempFolder.root, "art1.png").apply { writeBytes(fakePngBytes(1200, 1600, 10)) }
    val imgFile2 = File(tempFolder.root, "art2.png").apply { writeBytes(fakePngBytes(1920, 1080, 20)) }

    val saved1 = repoA.importFile(
      sourceFile = imgFile1,
      mimeTypeHint = "image/png",
      originalFilename = "art1.png",
      tags = listOf(Tag(TagNamespace.ARTIST, "mika"), Tag(TagNamespace.GENERAL, "portrait")),
      sources = listOf("https://x.com/mika/status/123?s=20", "https://www.pixiv.net/artworks/456"),
      note = "First piece",
      nowMillis = 1000L,
    )
    val saved2 = repoA.importFile(
      sourceFile = imgFile2,
      mimeTypeHint = "image/png",
      originalFilename = "art2.png",
      tags = listOf(Tag(TagNamespace.ARTIST, "mika"), Tag(TagNamespace.GENERAL, "landscape")),
      sources = listOf("https://x.com/mika/status/999"),
      note = null,
      nowMillis = 2000L,
    )

    // Multi-tag AND search on Vault A
    val filtered = repoA.searchPosts(
      SearchQuery(
        requiredTags = listOf(Tag(TagNamespace.ARTIST, "mika"), Tag(TagNamespace.GENERAL, "portrait")),
      ),
    )
    assertEquals(listOf(saved1.sha256), filtered.map { it.sha256 })

    // Export Vault A to ZIP in memory
    val zipBytes = ByteArrayOutputStream().also { portA.exportToZip(it, nowMillis = 3000L) }.toByteArray()

    // Import into fresh Vault B
    val vaultBDir = tempFolder.newFolder("vaultB")
    val opLogB = OpLogStore(vaultBDir)
    val blobB = BlobStore(opLogB.mediaDir)
    val indexB = InMemoryVaultIndex()
    val portB = VaultPortability(opLogB, blobB, indexB)

    val summary = portB.importFromZip(ByteArrayInputStream(zipBytes), nowMillis = 4000L)
    assertEquals(2, summary.blobsAdded)
    assertEquals(0, summary.blobsCorrupted)
    assertEquals(2, summary.totalPostsAfterImport)

    assertEquals(indexA.getPostDetail(saved1.sha256), indexB.getPostDetail(saved1.sha256))
    assertEquals(indexA.getPostDetail(saved2.sha256), indexB.getPostDetail(saved2.sha256))

    // Export to folder, remove ops/ to test snapshot-only migration import, and corrupt one blob
    val exportDir = tempFolder.newFolder("dirExport")
    portA.exportToDirectory(exportDir, nowMillis = 5000L)
    File(exportDir, "ops").deleteRecursively()
    val blob2File = File(exportDir, "media/${saved2.sha256.take(2)}/${saved2.sha256}.png")
    blob2File.writeBytes(byteArrayOf(0, 1, 2, 3)) // corrupt blob 2

    val vaultCDir = tempFolder.newFolder("vaultC")
    val opLogC = OpLogStore(vaultCDir)
    val blobC = BlobStore(opLogC.mediaDir)
    val indexC = InMemoryVaultIndex()
    val portC = VaultPortability(opLogC, blobC, indexC)

    val dirSummary = portC.importFromDirectory(exportDir, nowMillis = 6000L)
    assertEquals(1, dirSummary.blobsAdded)
    assertEquals(1, dirSummary.blobsCorrupted)
    assertEquals(2, dirSummary.totalPostsAfterImport) // metadata synthesized from snapshot.json
    assertEquals("First piece", indexC.getPostDetail(saved1.sha256)?.note)
  }
}
