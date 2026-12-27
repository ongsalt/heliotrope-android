package lt.ongsa.heliotrope.android.data

import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.test.runTest
import lt.ongsa.heliotrope.android.data.index.InMemoryVaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.repository.BatchImportRequest
import lt.ongsa.heliotrope.android.data.repository.BatchImportTagDraft
import lt.ongsa.heliotrope.android.data.repository.ImportDuplicateAction
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatchImportTest {
  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun fakePng(seed: Byte): File {
    val file = tempFolder.newFile("batch_$seed.png")
    val bytes = ByteBuffer.allocate(28)
      .put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
      .putInt(13)
      .put("IHDR".toByteArray(Charsets.US_ASCII))
      .putInt(800)
      .putInt(600)
      .put(byteArrayOf(seed, 7, 8, 9))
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
  fun findExistingTagNeverWritesToOpLog() = runTest {
    val repo = createRepo()
    val statsBefore = repo.getStats()
    val missing = repo.findExistingTag(ParsedTagInput(TagNamespace.ARTIST, "unknown_artist"))
    assertNull(missing)
    assertEquals(statsBefore.opCount, repo.getStats().opCount)
    assertEquals(0, repo.getStats().tagCount)
  }

  @Test
  fun importBatchCommitsAtomicallyDeduplicatesPendingTagsAndPreservesOrder() = runTest {
    val repo = createRepo()
    val img1 = fakePng(1)
    val img2 = fakePng(2)
    val img3 = fakePng(3)

    val revBefore = repo.revision.value
    val result = repo.importBatch(
      requests = listOf(
        BatchImportRequest(
          sourceFile = img1,
          mimeTypeHint = "image/png",
          originalFilename = "1.png",
          tags = listOf(
            BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.ARTIST, "shared_artist")),
            BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.CHARACTER, "char_one")),
          ),
          sources = listOf("https://x.com/shared_artist/status/1"),
          note = "First",
        ),
        BatchImportRequest(
          sourceFile = img2,
          mimeTypeHint = "image/png",
          originalFilename = "2.png",
          tags = listOf(
            BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.ARTIST, "shared_artist")),
            BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.CHARACTER, "char_two")),
          ),
          sources = listOf("https://x.com/shared_artist/status/1"),
          note = "Second",
        ),
        BatchImportRequest(
          sourceFile = img3,
          mimeTypeHint = "image/png",
          originalFilename = "3.png",
          tags = listOf(
            BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.ARTIST, "shared_artist")),
          ),
          sources = listOf("https://x.com/shared_artist/status/1"),
          note = null,
        ),
      ),
      nowMillis = 5000L,
    )

    assertEquals(3, result.newCount)
    assertEquals(0, result.mergedCount)
    assertEquals(revBefore + 1, repo.revision.value)
    // shared_artist must be created ONCE across all 3 images (3 total tags, not 5!)
    assertEquals(3, repo.getStats().tagCount)

    // Under NEWEST, order must be exact [img1, img2, img3]
    val postsNewest = repo.searchPosts(SearchQuery(sortOrder = SortOrder.NEWEST))
    assertEquals(result.savedShas, postsNewest.map { it.sha256 })

    // Re-importing img1 as SKIP and img2 as MERGE_METADATA
    val revBeforeMerge = repo.revision.value
    val second = repo.importBatch(
      requests = listOf(
        BatchImportRequest(
          sourceFile = img1,
          mimeTypeHint = "image/png",
          originalFilename = "1.png",
          tags = listOf(BatchImportTagDraft.Pending(ParsedTagInput(null, "ignored_tag"))),
          sources = emptyList(),
          note = null,
          duplicateAction = ImportDuplicateAction.SKIP,
        ),
        BatchImportRequest(
          sourceFile = img2,
          mimeTypeHint = "image/png",
          originalFilename = "2.png",
          tags = listOf(BatchImportTagDraft.Pending(ParsedTagInput(null, "merged_tag"))),
          sources = listOf("https://pixiv.net/artworks/999"),
          note = null,
          duplicateAction = ImportDuplicateAction.MERGE_METADATA,
        ),
      ),
      nowMillis = 6000L,
    )

    assertEquals(0, second.newCount)
    assertEquals(1, second.mergedCount)
    assertEquals(1, second.skippedCount)
    assertEquals(revBeforeMerge + 1, repo.revision.value)

    val mergedDetail = repo.getPostDetail(result.savedShas[1])!!
    assertEquals(
      setOf("artist:shared_artist", "character:char_two", "merged_tag"),
      mergedDetail.tags.map { it.displayText }.toSet(),
    )
    assertEquals(
      setOf("https://x.com/shared_artist/status/1", "https://pixiv.net/artworks/999"),
      mergedDetail.sources.toSet(),
    )
    // Skipped img1 must NOT have ignored_tag
    assertNull(repo.findExistingTag(ParsedTagInput(null, "ignored_tag")))
  }

  @Test
  fun batchAddPostTagsAppliesPerPostDraftsAtomicallyAndDeduplicatesNewTags() = runTest {
    val repo = createRepo()
    val p1 = repo.importFile(fakePng(21), "image/png", "21.png", tags = emptyList(), sources = emptyList(), note = null, nowMillis = 1000L)
    val p2 = repo.importFile(fakePng(22), "image/png", "22.png", tags = emptyList(), sources = emptyList(), note = null, nowMillis = 1001L)

    val revBefore = repo.revision.value
    val linksAdded = repo.batchAddPostTags(
      mapOf(
        p1.sha256 to listOf(
          BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.GENERAL, "portrait")),
          BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.CHARACTER, "miku")),
        ),
        p2.sha256 to listOf(
          BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.GENERAL, "portrait")),
          BatchImportTagDraft.Pending(ParsedTagInput(TagNamespace.CHARACTER, "rin")),
        ),
      ),
      nowMillis = 2000L,
    )

    assertEquals(4, linksAdded)
    assertEquals(revBefore + 1, repo.revision.value)
    // portrait created once, plus miku and rin = 3 unique tags
    assertEquals(3, repo.getStats().tagCount)
    assertEquals(setOf("portrait", "character:miku"), repo.getPostDetail(p1.sha256)!!.tags.map { it.displayText }.toSet())
    assertEquals(setOf("portrait", "character:rin"), repo.getPostDetail(p2.sha256)!!.tags.map { it.displayText }.toSet())
  }
}
