package lt.ongsa.heliotrope.android.data

import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.test.runTest
import lt.ongsa.heliotrope.android.data.index.InMemoryVaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatchActionsTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun fakePng(seed: Byte): File {
    val file = tempFolder.newFile("img_$seed.png")
    val bytes = ByteBuffer.allocate(28)
      .put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
      .putInt(13)
      .put("IHDR".toByteArray(Charsets.US_ASCII))
      .putInt(640)
      .putInt(480)
      .put(byteArrayOf(seed, 1, 2, 3))
      .array()
    file.writeBytes(bytes)
    return file
  }

  private fun createRepo(): VaultRepository {
    val vaultRoot = tempFolder.newFolder("vault")
    val opLogStore = OpLogStore(vaultRoot)
    val blobStore = BlobStore(opLogStore.mediaDir)
    val index = InMemoryVaultIndex()
    return VaultRepository(opLogStore, blobStore, index)
  }

  @Test
  fun batchAddAndRemoveTagsAreAtomicAndIdempotent() = runTest {
    val repo = createRepo()
    val tagA = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.CHARACTER, "miku"), nowMillis = 1000L)
    val tagB = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.GENERAL, "blue_hair"), nowMillis = 1001L)
    val tagC = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.ARTIST, "alice"), nowMillis = 1002L)

    val p1 = repo.importFile(fakePng(1), "image/png", "1.png", tags = listOf(tagA), sources = emptyList(), note = null, nowMillis = 2000L)
    val p2 = repo.importFile(fakePng(2), "image/png", "2.png", tags = emptyList(), sources = emptyList(), note = null, nowMillis = 2001L)
    val p3 = repo.importFile(fakePng(3), "image/png", "3.png", tags = listOf(tagA, tagB), sources = emptyList(), note = null, nowMillis = 2002L)

    val revBeforeAdd = repo.revision.value
    // p1 already has tagA, p3 already has tagA+tagB -> only 3 missing links should be added (p1:B, p2:A, p2:B)
    val addedLinks = repo.batchAddTags(listOf(p1.sha256, p2.sha256, p3.sha256), listOf(tagA, tagB), nowMillis = 3000L)
    assertEquals(3, addedLinks)
    assertEquals(revBeforeAdd + 1, repo.revision.value)

    // Re-running with same tags emits 0 ops and does not bump revision
    val secondAdd = repo.batchAddTags(listOf(p1.sha256, p2.sha256), listOf(tagA, tagB), nowMillis = 3001L)
    assertEquals(0, secondAdd)
    assertEquals(revBeforeAdd + 1, repo.revision.value)

    // Add tagC to p2 only, then verify getTagsForPosts counts
    repo.batchAddTags(listOf(p2.sha256), listOf(tagC), nowMillis = 3002L)
    val tagsSummary = repo.getTagsForPosts(listOf(p1.sha256, p2.sha256, p3.sha256))
    assertEquals(mapOf(tagA.id to 3, tagB.id to 3, tagC.id to 1), tagsSummary.associate { it.tag.id to it.postCount })

    // Batch remove tagA and tagC from p1 & p2 (3 links total: p1:A, p2:A, p2:C; p3 keeps tagA)
    val revBeforeRemove = repo.revision.value
    val removedLinks = repo.batchRemoveTags(listOf(p1.sha256, p2.sha256), listOf(tagA.id, tagC.id), nowMillis = 4000L)
    assertEquals(3, removedLinks)
    assertEquals(revBeforeRemove + 1, repo.revision.value)

    assertEquals(listOf(tagB.id), repo.getPostDetail(p1.sha256)!!.tags.map { it.id })
    assertEquals(listOf(tagB.id), repo.getPostDetail(p2.sha256)!!.tags.map { it.id })
    assertEquals(setOf(tagA.id, tagB.id), repo.getPostDetail(p3.sha256)!!.tags.map { it.id }.toSet())
  }

  @Test
  fun batchDeletePostsRemovesBlobsAndWritesSingleRevision() = runTest {
    val repo = createRepo()
    val p1 = repo.importFile(fakePng(10), "image/png", "10.png", tags = emptyList(), sources = emptyList(), note = null, nowMillis = 1000L)
    val p2 = repo.importFile(fakePng(11), "image/png", "11.png", tags = emptyList(), sources = emptyList(), note = null, nowMillis = 1001L)
    val p3 = repo.importFile(fakePng(12), "image/png", "12.png", tags = emptyList(), sources = emptyList(), note = null, nowMillis = 1002L)

    val blob1 = repo.mediaFileFor(p1.sha256, "png")
    val blob2 = repo.mediaFileFor(p2.sha256, "png")
    val blob3 = repo.mediaFileFor(p3.sha256, "png")
    assertTrue(blob1.exists() && blob2.exists() && blob3.exists())

    val revBefore = repo.revision.value
    val deletedCount = repo.batchDeletePosts(listOf(p1.sha256, p2.sha256, "nonexistent"), nowMillis = 2000L)
    assertEquals(2, deletedCount)
    assertEquals(revBefore + 1, repo.revision.value)

    assertNull(repo.getPostDetail(p1.sha256))
    assertNull(repo.getPostDetail(p2.sha256))
    assertFalse(blob1.exists())
    assertFalse(blob2.exists())
    assertTrue(repo.hasActivePost(p3.sha256))
    assertTrue(blob3.exists())

    // Rebuild index from op-log must preserve the batch delete tombstones
    repo.rebuildIndexFromOpLog()
    assertNull(repo.getPostDetail(p1.sha256))
    assertNull(repo.getPostDetail(p2.sha256))
    assertTrue(repo.hasActivePost(p3.sha256))
  }
}
