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
import lt.ongsa.heliotrope.android.data.repository.TagMutationResult
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.data.storage.VaultPortability
import lt.ongsa.heliotrope.android.domain.model.ParsedTagInput
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.util.parseTagInput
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
  fun crdtReplayConvergesDeterministicallyIncludingTagRenameAndAliases() {
    val sha = sha256Hex(fakePngBytes(800, 600, 1))
    val ops = listOf(
      VaultOp("010", 900L, "dev_1", VaultOpType.TAG_UPSERT, tagId = "tag_a", tagNamespace = "general", tagName = "old_name"),
      VaultOp("011", 950L, "dev_2", VaultOpType.TAG_UPSERT, tagId = "tag_a", tagNamespace = "artist", tagName = "mika_pikazo"),
      VaultOp("012", 960L, "dev_2", VaultOpType.TAG_ALIAS_ADD, tagId = "tag_a", alias = "pikazo"),
      VaultOp("013", 970L, "dev_1", VaultOpType.TAG_UPSERT, tagId = "tag_b", tagNamespace = "general", tagName = "sky"),
      VaultOp("01A", 1000L, "dev_1", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 800, height = 600, fileSize = 28, createdAt = 1000L),
      VaultOp("01B", 1100L, "dev_1", VaultOpType.POST_TAG_ADD, sha, tagId = "tag_a"),
      VaultOp("01C", 1150L, "dev_2", VaultOpType.POST_TAG_ADD, sha, tagId = "tag_b"),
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
    assertEquals(2, detailFwd!!.tags.size)
    assertEquals("mika_pikazo", detailFwd.tags[0].name)
    assertEquals(TagNamespace.ARTIST, detailFwd.tags[0].namespace)
    assertEquals(listOf("pikazo"), detailFwd.tags[0].aliases)
    assertEquals("winning note", detailFwd.note)
  }

  @Test
  fun legacyV1PostTagOpsWithoutTagIdStillReplayCleanly() {
    val sha = sha256Hex(fakePngBytes(640, 480, 9))
    val idx = InMemoryVaultIndex()
    idx.applyOps(
      listOf(
        VaultOp("01A", 100L, "dev_1", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 640, height = 480, fileSize = 28, createdAt = 100L),
        // Legacy v1 op: tagId is null, only tagNamespace + tagName present
        VaultOp("01B", 110L, "dev_1", VaultOpType.POST_TAG_ADD, sha, tagId = null, tagNamespace = "artist", tagName = "legacy_artist"),
      ),
    )

    val detail = idx.getPostDetail(sha)
    assertNotNull(detail)
    assertEquals(1, detail!!.tags.size)
    assertEquals(TagNamespace.ARTIST, detail.tags[0].namespace)
    assertEquals("legacy_artist", detail.tags[0].name)

    // Namespace-free search finds the legacy artist tag without typing `artist:`!
    val found = idx.searchPosts(SearchQuery(filters = listOf(SearchFilter.ByTerm("legacy_artist"))))
    assertEquals(listOf(sha), found.map { it.sha256 })
  }

  @Test
  fun tagRenameAliasMergeAndNamespaceFreeSearchWorkEndToEnd() = runTest {
    val vaultDir = tempFolder.newFolder("vaultTags")
    val opLog = OpLogStore(vaultDir)
    val blob = BlobStore(opLog.mediaDir)
    val index = InMemoryVaultIndex()
    val repo = VaultRepository(opLog, blob, index)

    val img1 = File(tempFolder.root, "miku.png").apply { writeBytes(fakePngBytes(1000, 1200, 3)) }
    val img2 = File(tempFolder.root, "frieren_char.png").apply { writeBytes(fakePngBytes(1000, 1200, 4)) }
    val img3 = File(tempFolder.root, "frieren_series.png").apply { writeBytes(fakePngBytes(1000, 1200, 5)) }

    val mikuTag = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.CHARACTER, "hatsune_miku"), nowMillis = 1000L)
    val artistTag = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.ARTIST, "old_handle"), nowMillis = 1010L)

    val p1 = repo.importFile(
      sourceFile = img1,
      mimeTypeHint = "image/png",
      originalFilename = "miku.png",
      tags = listOf(mikuTag, artistTag),
      sources = emptyList(),
      note = null,
      nowMillis = 1100L,
    )

    // 1. Add alias `miku` to `character:hatsune_miku` and rename `artist:old_handle` -> `artist:mika_pikazo`
    val updatedMiku = repo.updateTag(mikuTag.id, TagNamespace.CHARACTER, "hatsune_miku", listOf("miku", "vocaloid_01"), nowMillis = 1200L)
    assertTrue(updatedMiku is TagMutationResult.Success)
    val renamedArtist = repo.updateTag(artistTag.id, TagNamespace.ARTIST, "mika_pikazo", listOf("mp"), nowMillis = 1210L)
    assertTrue(renamedArtist is TagMutationResult.Success)

    // Existing post immediately reflects renamed tag!
    val p1Detail = repo.getPostDetail(p1.sha256)!!
    assertTrue(p1Detail.tags.any { it.id == artistTag.id && it.name == "mika_pikazo" })

    // 2. Search WITHOUT namespace prefix (`miku` and `mika_pikazo`) resolves directly to tag entities!
    val mikuFilter = repo.resolveSearchFilter(parseTagInput("miku")!!)
    val artistFilter = repo.resolveSearchFilter(parseTagInput("mika_pikazo")!!)
    assertTrue(mikuFilter is SearchFilter.ByTag)
    assertEquals(mikuTag.id, (mikuFilter as SearchFilter.ByTag).tag.id)
    assertTrue(artistFilter is SearchFilter.ByTag)
    assertEquals(artistTag.id, (artistFilter as SearchFilter.ByTag).tag.id)

    val found = repo.searchPosts(SearchQuery(filters = listOf(mikuFilter, artistFilter)))
    assertEquals(listOf(p1.sha256), found.map { it.sha256 })

    // 3. Autocomplete finds alias with matchedAlias populated
    val suggestions = repo.suggestTags("miku")
    assertEquals(mikuTag.id, suggestions.first().tag.id)
    assertEquals("miku", suggestions.first().matchedAlias)

    // 4. Tagging with bare alias `miku` reuses `character:hatsune_miku` instead of creating `general:miku`!
    val resolvedAgain = repo.resolveOrCreateTag(parseTagInput("miku")!!, nowMillis = 1300L)
    assertEquals(mikuTag.id, resolvedAgain.id)

    // 5. Same bare name across multiple namespaces (`character:frieren` & `copyright:frieren`)
    val charFrieren = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.CHARACTER, "frieren"), nowMillis = 1400L)
    val copyFrieren = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.COPYRIGHT, "frieren"), nowMillis = 1410L)
    val p2 = repo.importFile(img2, "image/png", "f2.png", tags = listOf(charFrieren), sources = emptyList(), note = null, nowMillis = 1420L)
    val p3 = repo.importFile(img3, "image/png", "f3.png", tags = listOf(copyFrieren), sources = emptyList(), note = null, nowMillis = 1430L)

    val bareFrieren = repo.resolveSearchFilter(parseTagInput("frieren")!!)
    assertTrue(bareFrieren is SearchFilter.ByTerm)
    val bothPosts = repo.searchPosts(SearchQuery(filters = listOf(bareFrieren)))
    assertEquals(setOf(p2.sha256, p3.sha256), bothPosts.map { it.sha256 }.toSet())

    // 6. Merging duplicate tag moves posts and preserves old name as alias
    val dupTag = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.GENERAL, "miku_dup"), nowMillis = 1500L)
    repo.updatePostMetadata(p2.sha256, listOf(charFrieren, dupTag), emptyList(), null, nowMillis = 1510L)
    val merged = repo.mergeTag(sourceTagId = dupTag.id, targetTagId = mikuTag.id, nowMillis = 1520L)
    assertNotNull(merged)
    assertTrue("miku_dup" in merged!!.aliases)
    assertNull(repo.getTagById(dupTag.id))
    assertTrue(repo.getPostDetail(p2.sha256)!!.tags.any { it.id == mikuTag.id })
  }

  @Test
  fun deleteTombstonePreventsResurrectionUntilLaterReimport() {
    val sha = sha256Hex(fakePngBytes(500, 500, 2))
    val idx = InMemoryVaultIndex()
    idx.applyOps(
      listOf(
        VaultOp("01A", 100L, "dev_1", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 500, height = 500, fileSize = 28, createdAt = 100L),
        VaultOp("01B", 200L, "dev_1", VaultOpType.POST_DELETE, sha),
        VaultOp("01C", 150L, "dev_2", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 500, height = 500, fileSize = 28, createdAt = 150L),
      ),
    )
    assertFalse(idx.hasActivePost(sha))
    assertNull(idx.getPostDetail(sha))

    idx.applyOps(
      listOf(
        VaultOp("01D", 300L, "dev_1", VaultOpType.POST_UPSERT, sha, mimeType = "image/png", ext = "png", width = 500, height = 500, fileSize = 28, createdAt = 300L),
      ),
    )
    assertTrue(idx.hasActivePost(sha))
  }

  @Test
  fun zipAndSnapshotPortabilityRoundTripPreservesTagEntitiesAndAliases() = runTest {
    val vaultADir = tempFolder.newFolder("vaultA")
    val opLogA = OpLogStore(vaultADir)
    val blobA = BlobStore(opLogA.mediaDir)
    val indexA = InMemoryVaultIndex()
    val repoA = VaultRepository(opLogA, blobA, indexA)
    val portA = VaultPortability(opLogA, blobA, indexA)

    val imgFile1 = File(tempFolder.root, "art1.png").apply { writeBytes(fakePngBytes(1200, 1600, 10)) }
    val imgFile2 = File(tempFolder.root, "art2.png").apply { writeBytes(fakePngBytes(1920, 1080, 20)) }

    val mikaTag = (repoA.createTag(TagNamespace.ARTIST, "mika", listOf("mk"), nowMillis = 900L) as TagMutationResult.Success).tag
    val portraitTag = repoA.resolveOrCreateTag(ParsedTagInput(TagNamespace.GENERAL, "portrait"), nowMillis = 910L)
    val landscapeTag = repoA.resolveOrCreateTag(ParsedTagInput(TagNamespace.GENERAL, "landscape"), nowMillis = 920L)

    val saved1 = repoA.importFile(
      sourceFile = imgFile1,
      mimeTypeHint = "image/png",
      originalFilename = "art1.png",
      tags = listOf(mikaTag, portraitTag),
      sources = listOf("https://x.com/mika/status/123?s=20", "https://www.pixiv.net/artworks/456"),
      note = "First piece",
      importMethod = "share_url:vxtwitter",
      nowMillis = 1000L,
    )
    val saved2 = repoA.importFile(
      sourceFile = imgFile2,
      mimeTypeHint = "image/png",
      originalFilename = "art2.png",
      tags = listOf(mikaTag, landscapeTag),
      sources = listOf("https://x.com/mika/status/999"),
      note = null,
      importMethod = "photo_picker",
      nowMillis = 2000L,
    )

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
    assertEquals("share_url:vxtwitter", indexB.getPostDetail(saved1.sha256)?.importMethod)
    assertEquals("photo_picker", indexB.getPostDetail(saved2.sha256)?.importMethod)
    assertEquals(listOf("mk"), indexB.getTagById(mikaTag.id)?.aliases)

    // Snapshot-only import (ops/ removed) preserves aliases + detects corrupted blob
    val exportDir = tempFolder.newFolder("dirExport")
    portA.exportToDirectory(exportDir, nowMillis = 5000L)
    File(exportDir, "ops").deleteRecursively()
    File(exportDir, "media/${saved2.sha256.take(2)}/${saved2.sha256}.png").writeBytes(byteArrayOf(0, 1, 2, 3))

    val vaultCDir = tempFolder.newFolder("vaultC")
    val opLogC = OpLogStore(vaultCDir)
    val blobC = BlobStore(opLogC.mediaDir)
    val indexC = InMemoryVaultIndex()
    val portC = VaultPortability(opLogC, blobC, indexC)

    val dirSummary = portC.importFromDirectory(exportDir, nowMillis = 6000L)
    assertEquals(1, dirSummary.blobsAdded)
    assertEquals(1, dirSummary.blobsCorrupted)
    assertEquals(2, dirSummary.totalPostsAfterImport)
    assertEquals("share_url:vxtwitter", indexC.getPostDetail(saved1.sha256)?.importMethod)
    assertEquals(listOf("mk"), indexC.getTagById(mikaTag.id)?.aliases)
  }

  @Test
  fun suggestTagsSortsByImageCountDescending() = runTest {
    val vaultDir = tempFolder.newFolder("vault-suggest-order")
    val opLog = OpLogStore(vaultDir)
    val blob = BlobStore(opLog.mediaDir)
    val index = InMemoryVaultIndex()
    val repo = VaultRepository(opLog, blob, index)

    val img1 = File(tempFolder.root, "s1.png").apply { writeBytes(fakePngBytes(100, 100, 0x11)) }
    val img2 = File(tempFolder.root, "s2.png").apply { writeBytes(fakePngBytes(100, 100, 0x22)) }
    val img3 = File(tempFolder.root, "s3.png").apply { writeBytes(fakePngBytes(100, 100, 0x33)) }

    val popularPartial = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.GENERAL, "1girl"), nowMillis = 1000L)
    val rareExact = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.GENERAL, "girl"), nowMillis = 1010L)
    val rarePrefix = repo.resolveOrCreateTag(ParsedTagInput(TagNamespace.GENERAL, "girl_in_red"), nowMillis = 1020L)

    repo.importFile(img1, "image/png", "s1.png", tags = listOf(popularPartial), sources = emptyList(), note = null, nowMillis = 1100L)
    repo.importFile(img2, "image/png", "s2.png", tags = listOf(popularPartial), sources = emptyList(), note = null, nowMillis = 1200L)
    repo.importFile(img3, "image/png", "s3.png", tags = listOf(rareExact, rarePrefix), sources = emptyList(), note = null, nowMillis = 1300L)

    val suggestions = repo.suggestTags("girl")
    assertEquals(
      listOf(popularPartial.id, rareExact.id, rarePrefix.id),
      suggestions.map { it.tag.id },
    )
  }
}
