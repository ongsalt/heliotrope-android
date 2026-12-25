package lt.ongsa.heliotrope.android.data.index

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import lt.ongsa.heliotrope.android.data.oplog.VaultOp
import lt.ongsa.heliotrope.android.data.oplog.VaultOpType
import lt.ongsa.heliotrope.android.data.oplog.isNewerStamp
import lt.ongsa.heliotrope.android.domain.model.PostDetail
import lt.ongsa.heliotrope.android.domain.model.PostSummary
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.Tag
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName

/**
 * Rebuildable SQLite derived index backed by Android's built-in SQLite (WAL mode, FK enforced).
 * Mirrors [InMemoryVaultIndex]'s exact CRDT LWW / LWW-Element-Set semantics.
 */
class SqliteVaultIndex(
  context: Context,
  dbName: String = DB_NAME,
) : SQLiteOpenHelper(context, dbName, null, DB_VERSION), VaultIndex {

  init {
    setWriteAheadLoggingEnabled(true)
  }

  override fun onConfigure(db: SQLiteDatabase) {
    super.onConfigure(db)
    db.setForeignKeyConstraintsEnabled(true)
  }

  override fun onCreate(db: SQLiteDatabase) {
    createSchema(db)
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    // Index is purely derived from ops/*.jsonl; drop and let repository replay on schema bump.
    dropSchema(db)
    createSchema(db)
  }

  private fun createSchema(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE posts (
        sha256 TEXT PRIMARY KEY,
        mime_type TEXT NOT NULL,
        extension TEXT NOT NULL,
        width INTEGER NOT NULL,
        height INTEGER NOT NULL,
        file_size INTEGER NOT NULL,
        original_filename TEXT,
        note TEXT,
        note_ts INTEGER NOT NULL,
        note_op_id TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        deleted_at INTEGER,
        state_ts INTEGER NOT NULL,
        state_op_id TEXT NOT NULL
      )
      """.trimIndent(),
    )

    db.execSQL(
      """
      CREATE TABLE tags (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        namespace TEXT NOT NULL,
        name TEXT NOT NULL,
        UNIQUE(namespace, name)
      )
      """.trimIndent(),
    )

    db.execSQL(
      """
      CREATE TABLE post_tags (
        post_sha256 TEXT NOT NULL REFERENCES posts(sha256) ON DELETE CASCADE,
        tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
        is_active INTEGER NOT NULL,
        updated_ts INTEGER NOT NULL,
        updated_op_id TEXT NOT NULL,
        PRIMARY KEY(post_sha256, tag_id)
      )
      """.trimIndent(),
    )

    db.execSQL(
      """
      CREATE TABLE post_sources (
        post_sha256 TEXT NOT NULL REFERENCES posts(sha256) ON DELETE CASCADE,
        url TEXT NOT NULL,
        is_active INTEGER NOT NULL,
        updated_ts INTEGER NOT NULL,
        updated_op_id TEXT NOT NULL,
        PRIMARY KEY(post_sha256, url)
      )
      """.trimIndent(),
    )

    db.execSQL(
      """
      CREATE TABLE applied_ops (
        op_id TEXT PRIMARY KEY,
        device_id TEXT NOT NULL,
        ts INTEGER NOT NULL
      )
      """.trimIndent(),
    )

    db.execSQL("CREATE INDEX idx_posts_active_created ON posts(deleted_at, created_at DESC, sha256)")
    db.execSQL("CREATE INDEX idx_post_tags_lookup ON post_tags(tag_id, is_active, post_sha256)")
    db.execSQL("CREATE INDEX idx_post_tags_post ON post_tags(post_sha256, is_active)")
    db.execSQL("CREATE INDEX idx_tags_ns_name ON tags(namespace, name)")
    db.execSQL("CREATE INDEX idx_post_sources_post ON post_sources(post_sha256, is_active)")
  }

  private fun dropSchema(db: SQLiteDatabase) {
    db.execSQL("DROP TABLE IF EXISTS post_tags")
    db.execSQL("DROP TABLE IF EXISTS post_sources")
    db.execSQL("DROP TABLE IF EXISTS tags")
    db.execSQL("DROP TABLE IF EXISTS posts")
    db.execSQL("DROP TABLE IF EXISTS applied_ops")
  }

  @Synchronized
  override fun applyOps(ops: List<VaultOp>): Int {
    if (ops.isEmpty()) return 0
    val db = writableDatabase
    var applied = 0
    db.beginTransaction()
    try {
      for (op in ops) {
        if (recordOpIfNew(db, op)) {
          applySingleOp(db, op)
          applied++
        }
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    return applied
  }

  @Synchronized
  override fun clearAndReplay(ops: List<VaultOp>) {
    val db = writableDatabase
    db.beginTransaction()
    try {
      db.execSQL("DELETE FROM post_tags")
      db.execSQL("DELETE FROM post_sources")
      db.execSQL("DELETE FROM tags")
      db.execSQL("DELETE FROM posts")
      db.execSQL("DELETE FROM applied_ops")
      for (op in ops) {
        if (recordOpIfNew(db, op)) {
          applySingleOp(db, op)
        }
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  private fun recordOpIfNew(db: SQLiteDatabase, op: VaultOp): Boolean {
    val values = ContentValues().apply {
      put("op_id", op.opId)
      put("device_id", op.deviceId)
      put("ts", op.ts)
    }
    return db.insertWithOnConflict("applied_ops", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
  }

  private fun ensurePostRowExists(db: SQLiteDatabase, op: VaultOp) {
    val values = ContentValues().apply {
      put("sha256", op.postSha256)
      put("mime_type", op.mimeType ?: "image/jpeg")
      put("extension", op.ext ?: "jpg")
      put("width", op.width ?: 0)
      put("height", op.height ?: 0)
      put("file_size", op.fileSize ?: 0L)
      put("original_filename", op.originalFilename)
      putNull("note")
      put("note_ts", UNSET_TS)
      put("note_op_id", "")
      put("created_at", op.createdAt ?: op.ts)
      put("updated_at", op.ts)
      putNull("deleted_at")
      put("state_ts", UNSET_TS)
      put("state_op_id", "")
    }
    db.insertWithOnConflict("posts", null, values, SQLiteDatabase.CONFLICT_IGNORE)
  }

  private fun applySingleOp(db: SQLiteDatabase, op: VaultOp) {
    ensurePostRowExists(db, op)

    // Keep updated_at monotonically advancing.
    db.execSQL(
      "UPDATE posts SET updated_at = CASE WHEN ? > updated_at THEN ? ELSE updated_at END WHERE sha256 = ?",
      arrayOf<Any>(op.ts, op.ts, op.postSha256),
    )

    when (op.type) {
      VaultOpType.POST_UPSERT -> applyPostUpsert(db, op)
      VaultOpType.POST_DELETE -> applyPostDelete(db, op)
      VaultOpType.POST_SET_NOTE -> applyPostSetNote(db, op)
      VaultOpType.POST_TAG_ADD -> applyPostTag(db, op, wantActive = true)
      VaultOpType.POST_TAG_REMOVE -> applyPostTag(db, op, wantActive = false)
      VaultOpType.POST_SOURCE_ADD -> applyPostSource(db, op, wantActive = true)
      VaultOpType.POST_SOURCE_REMOVE -> applyPostSource(db, op, wantActive = false)
    }
  }

  private fun applyPostUpsert(db: SQLiteDatabase, op: VaultOp) {
    var curCreated = 0L
    var curOrigName: String? = null
    var curStateTs = UNSET_TS
    var curStateOpId = ""

    db.rawQuery(
      "SELECT created_at, original_filename, state_ts, state_op_id FROM posts WHERE sha256 = ?",
      arrayOf(op.postSha256),
    ).use { c ->
      if (c.moveToFirst()) {
        curCreated = c.getLong(0)
        curOrigName = if (c.isNull(1)) null else c.getString(1)
        curStateTs = c.getLong(2)
        curStateOpId = c.getString(3)
      }
    }

    val cv = ContentValues()
    if (op.mimeType != null) cv.put("mime_type", op.mimeType)
    if (op.ext != null) cv.put("extension", op.ext)
    if (op.width != null && op.width > 0) cv.put("width", op.width)
    if (op.height != null && op.height > 0) cv.put("height", op.height)
    if (op.fileSize != null && op.fileSize > 0L) cv.put("file_size", op.fileSize)
    if (op.originalFilename != null && curOrigName == null) {
      cv.put("original_filename", op.originalFilename)
    }
    val opCreated = op.createdAt ?: op.ts
    if (curCreated == 0L || opCreated < curCreated) {
      cv.put("created_at", opCreated)
    }
    if (isNewerStamp(op.ts, op.opId, curStateTs, curStateOpId)) {
      cv.putNull("deleted_at")
      cv.put("state_ts", op.ts)
      cv.put("state_op_id", op.opId)
    }
    if (cv.size() > 0) {
      db.update("posts", cv, "sha256 = ?", arrayOf(op.postSha256))
    }
  }

  private fun applyPostDelete(db: SQLiteDatabase, op: VaultOp) {
    var curStateTs = UNSET_TS
    var curStateOpId = ""
    db.rawQuery(
      "SELECT state_ts, state_op_id FROM posts WHERE sha256 = ?",
      arrayOf(op.postSha256),
    ).use { c ->
      if (c.moveToFirst()) {
        curStateTs = c.getLong(0)
        curStateOpId = c.getString(1)
      }
    }
    if (isNewerStamp(op.ts, op.opId, curStateTs, curStateOpId)) {
      val cv = ContentValues().apply {
        put("deleted_at", op.ts)
        put("state_ts", op.ts)
        put("state_op_id", op.opId)
      }
      db.update("posts", cv, "sha256 = ?", arrayOf(op.postSha256))
    }
  }

  private fun applyPostSetNote(db: SQLiteDatabase, op: VaultOp) {
    var curNoteTs = UNSET_TS
    var curNoteOpId = ""
    db.rawQuery(
      "SELECT note_ts, note_op_id FROM posts WHERE sha256 = ?",
      arrayOf(op.postSha256),
    ).use { c ->
      if (c.moveToFirst()) {
        curNoteTs = c.getLong(0)
        curNoteOpId = c.getString(1)
      }
    }
    if (isNewerStamp(op.ts, op.opId, curNoteTs, curNoteOpId)) {
      val cleanNote = op.note?.takeIf { it.isNotBlank() }
      val cv = ContentValues().apply {
        if (cleanNote == null) putNull("note") else put("note", cleanNote)
        put("note_ts", op.ts)
        put("note_op_id", op.opId)
      }
      db.update("posts", cv, "sha256 = ?", arrayOf(op.postSha256))
    }
  }

  private fun applyPostTag(db: SQLiteDatabase, op: VaultOp, wantActive: Boolean) {
    val rawName = op.tagName ?: return
    val ns = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)
    val normalized = normalizeTagName(rawName)
    if (normalized.isEmpty()) return

    val tagId = getOrCreateTagId(db, ns.key, normalized)

    var existing = false
    var curTs = UNSET_TS
    var curOpId = ""
    db.rawQuery(
      "SELECT updated_ts, updated_op_id FROM post_tags WHERE post_sha256 = ? AND tag_id = ?",
      arrayOf(op.postSha256, tagId.toString()),
    ).use { c ->
      if (c.moveToFirst()) {
        existing = true
        curTs = c.getLong(0)
        curOpId = c.getString(1)
      }
    }

    if (!existing || isNewerStamp(op.ts, op.opId, curTs, curOpId)) {
      val cv = ContentValues().apply {
        put("post_sha256", op.postSha256)
        put("tag_id", tagId)
        put("is_active", if (wantActive) 1 else 0)
        put("updated_ts", op.ts)
        put("updated_op_id", op.opId)
      }
      db.insertWithOnConflict("post_tags", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
  }

  private fun applyPostSource(db: SQLiteDatabase, op: VaultOp, wantActive: Boolean) {
    val url = op.sourceUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return

    var existing = false
    var curTs = UNSET_TS
    var curOpId = ""
    db.rawQuery(
      "SELECT updated_ts, updated_op_id FROM post_sources WHERE post_sha256 = ? AND url = ?",
      arrayOf(op.postSha256, url),
    ).use { c ->
      if (c.moveToFirst()) {
        existing = true
        curTs = c.getLong(0)
        curOpId = c.getString(1)
      }
    }

    if (!existing || isNewerStamp(op.ts, op.opId, curTs, curOpId)) {
      val cv = ContentValues().apply {
        put("post_sha256", op.postSha256)
        put("url", url)
        put("is_active", if (wantActive) 1 else 0)
        put("updated_ts", op.ts)
        put("updated_op_id", op.opId)
      }
      db.insertWithOnConflict("post_sources", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
  }

  private fun getOrCreateTagId(db: SQLiteDatabase, namespace: String, name: String): Long {
    val cv = ContentValues().apply {
      put("namespace", namespace)
      put("name", name)
    }
    val inserted = db.insertWithOnConflict("tags", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    if (inserted != -1L) return inserted

    db.rawQuery(
      "SELECT id FROM tags WHERE namespace = ? AND name = ?",
      arrayOf(namespace, name),
    ).use { c ->
      if (c.moveToFirst()) return c.getLong(0)
    }
    error("Failed to resolve tag id for $namespace:$name")
  }

  override fun searchPosts(query: SearchQuery): List<PostSummary> {
    val db = readableDatabase
    val orderSql = when (query.sortOrder) {
      SortOrder.NEWEST -> "p.created_at DESC, p.sha256 ASC"
      SortOrder.OLDEST -> "p.created_at ASC, p.sha256 ASC"
    }

    val required = query.requiredTags.distinct()
    if (required.isEmpty()) {
      val out = ArrayList<PostSummary>()
      db.rawQuery(
        """
        SELECT p.sha256, p.mime_type, p.extension, p.width, p.height, p.file_size, p.created_at, p.updated_at
        FROM posts p
        WHERE p.deleted_at IS NULL AND p.state_ts > ?
        ORDER BY $orderSql
        """.trimIndent(),
        arrayOf(UNSET_TS.toString()),
      ).use { c ->
        while (c.moveToNext()) {
          out.add(
            PostSummary(
              sha256 = c.getString(0),
              mimeType = c.getString(1),
              extension = c.getString(2),
              width = c.getInt(3),
              height = c.getInt(4),
              fileSize = c.getLong(5),
              createdAt = c.getLong(6),
              updatedAt = c.getLong(7),
            ),
          )
        }
      }
      return out
    }

    // Resolve each required tag -> tag_id; if any doesn't exist, no post can match all of them.
    val tagIds = ArrayList<Long>(required.size)
    for (tag in required) {
      val id = findTagId(db, tag.namespace.key, tag.name) ?: return emptyList()
      tagIds.add(id)
    }

    val placeholders = tagIds.joinToString(",") { "?" }
    val args = ArrayList<String>(tagIds.size + 2).apply {
      add(UNSET_TS.toString())
      tagIds.forEach { add(it.toString()) }
      add(tagIds.size.toString())
    }.toTypedArray()

    val out = ArrayList<PostSummary>()
    db.rawQuery(
      """
      SELECT p.sha256, p.mime_type, p.extension, p.width, p.height, p.file_size, p.created_at, p.updated_at
      FROM posts p
      INNER JOIN post_tags pt ON pt.post_sha256 = p.sha256
      WHERE p.deleted_at IS NULL
        AND p.state_ts > ?
        AND pt.is_active = 1
        AND pt.tag_id IN ($placeholders)
      GROUP BY p.sha256
      HAVING COUNT(DISTINCT pt.tag_id) = ?
      ORDER BY $orderSql
      """.trimIndent(),
      args,
    ).use { c ->
      while (c.moveToNext()) {
        out.add(
          PostSummary(
            sha256 = c.getString(0),
            mimeType = c.getString(1),
            extension = c.getString(2),
            width = c.getInt(3),
            height = c.getInt(4),
            fileSize = c.getLong(5),
            createdAt = c.getLong(6),
            updatedAt = c.getLong(7),
          ),
        )
      }
    }
    return out
  }

  private fun findTagId(db: SQLiteDatabase, namespace: String, name: String): Long? {
    db.rawQuery(
      "SELECT id FROM tags WHERE namespace = ? AND name = ?",
      arrayOf(namespace, name),
    ).use { c ->
      return if (c.moveToFirst()) c.getLong(0) else null
    }
  }

  override fun getPostDetail(sha256: String): PostDetail? {
    val db = readableDatabase
    var mime = ""
    var ext = ""
    var width = 0
    var height = 0
    var fileSize = 0L
    var origName: String? = null
    var note: String? = null
    var createdAt = 0L
    var updatedAt = 0L

    db.rawQuery(
      """
      SELECT mime_type, extension, width, height, file_size, original_filename, note, created_at, updated_at
      FROM posts
      WHERE sha256 = ? AND deleted_at IS NULL AND state_ts > ?
      """.trimIndent(),
      arrayOf(sha256, UNSET_TS.toString()),
    ).use { c ->
      if (!c.moveToFirst()) return null
      mime = c.getString(0)
      ext = c.getString(1)
      width = c.getInt(2)
      height = c.getInt(3)
      fileSize = c.getLong(4)
      origName = if (c.isNull(5)) null else c.getString(5)
      note = if (c.isNull(6)) null else c.getString(6)
      createdAt = c.getLong(7)
      updatedAt = c.getLong(8)
    }

    val tags = ArrayList<Tag>()
    db.rawQuery(
      """
      SELECT t.namespace, t.name
      FROM tags t
      INNER JOIN post_tags pt ON pt.tag_id = t.id
      WHERE pt.post_sha256 = ? AND pt.is_active = 1
      """.trimIndent(),
      arrayOf(sha256),
    ).use { c ->
      while (c.moveToNext()) {
        tags.add(Tag(TagNamespace.fromExactKey(c.getString(0)), c.getString(1)))
      }
    }

    val sources = ArrayList<String>()
    db.rawQuery(
      """
      SELECT url FROM post_sources
      WHERE post_sha256 = ? AND is_active = 1
      ORDER BY url ASC
      """.trimIndent(),
      arrayOf(sha256),
    ).use { c ->
      while (c.moveToNext()) {
        sources.add(c.getString(0))
      }
    }

    return PostDetail(
      sha256 = sha256,
      mimeType = mime,
      extension = ext,
      width = width,
      height = height,
      fileSize = fileSize,
      originalFilename = origName,
      note = note,
      createdAt = createdAt,
      updatedAt = updatedAt,
      tags = tags.sorted(),
      sources = sources,
    )
  }

  override fun hasActivePost(sha256: String): Boolean {
    val db = readableDatabase
    db.rawQuery(
      "SELECT 1 FROM posts WHERE sha256 = ? AND deleted_at IS NULL AND state_ts > ? LIMIT 1",
      arrayOf(sha256, UNSET_TS.toString()),
    ).use { c ->
      return c.moveToFirst()
    }
  }

  override fun getAllTagsWithCounts(namespace: TagNamespace?, filterPrefix: String?): List<TagWithCount> {
    val db = readableDatabase
    val whereParts = ArrayList<String>()
    val args = ArrayList<String>()
    args.add(UNSET_TS.toString())

    if (namespace != null) {
      whereParts.add("t.namespace = ?")
      args.add(namespace.key)
    }

    val needle = filterPrefix?.trim()?.lowercase().orEmpty()
    if (needle.isNotEmpty()) {
      whereParts.add("(t.name LIKE ? OR (t.namespace || ':' || t.name) LIKE ?)")
      val like = "%$needle%"
      args.add(like)
      args.add(like)
    }

    val whereSql = if (whereParts.isEmpty()) "" else "WHERE ${whereParts.joinToString(" AND ")}"
    val out = ArrayList<TagWithCount>()
    db.rawQuery(
      """
      SELECT t.namespace, t.name, COUNT(pt.post_sha256) AS cnt
      FROM tags t
      INNER JOIN post_tags pt ON pt.tag_id = t.id AND pt.is_active = 1
      INNER JOIN posts p ON p.sha256 = pt.post_sha256 AND p.deleted_at IS NULL AND p.state_ts > ?
      $whereSql
      GROUP BY t.id
      ORDER BY cnt DESC, t.namespace ASC, t.name ASC
      """.trimIndent(),
      args.toTypedArray(),
    ).use { c ->
      while (c.moveToNext()) {
        out.add(
          TagWithCount(
            tag = Tag(TagNamespace.fromExactKey(c.getString(0)), c.getString(1)),
            postCount = c.getInt(2),
          ),
        )
      }
    }
    return out.sortedWith(compareByDescending<TagWithCount> { it.postCount }.thenBy { it.tag })
  }

  override fun suggestTags(rawPrefix: String, limit: Int): List<TagWithCount> {
    val trimmed = rawPrefix.trim().lowercase()
    if (trimmed.isEmpty()) {
      return getAllTagsWithCounts().take(limit)
    }
    val colonIdx = trimmed.indexOf(':')
    return if (colonIdx > 0) {
      val ns = TagNamespace.fromKeyOrShorthand(trimmed.substring(0, colonIdx))
      val namePart = normalizeTagName(trimmed.substring(colonIdx + 1))
      if (ns != null) {
        getAllTagsWithCounts(namespace = ns, filterPrefix = namePart).take(limit)
      } else {
        getAllTagsWithCounts(filterPrefix = trimmed).take(limit)
      }
    } else {
      getAllTagsWithCounts(filterPrefix = trimmed).take(limit)
    }
  }

  override fun getAllActivePostsForExport(): List<PostDetail> {
    val summaries = searchPosts(SearchQuery(sortOrder = SortOrder.NEWEST))
    return summaries.mapNotNull { getPostDetail(it.sha256) }
  }

  override fun getStats(deviceId: String): VaultStats {
    val db = readableDatabase
    var postCount = 0
    var totalBytes = 0L
    db.rawQuery(
      "SELECT COUNT(*), COALESCE(SUM(file_size), 0) FROM posts WHERE deleted_at IS NULL AND state_ts > ?",
      arrayOf(UNSET_TS.toString()),
    ).use { c ->
      if (c.moveToFirst()) {
        postCount = c.getInt(0)
        totalBytes = c.getLong(1)
      }
    }

    var tagCount = 0
    db.rawQuery(
      """
      SELECT COUNT(DISTINCT pt.tag_id)
      FROM post_tags pt
      INNER JOIN posts p ON p.sha256 = pt.post_sha256
      WHERE pt.is_active = 1 AND p.deleted_at IS NULL AND p.state_ts > ?
      """.trimIndent(),
      arrayOf(UNSET_TS.toString()),
    ).use { c ->
      if (c.moveToFirst()) tagCount = c.getInt(0)
    }

    var opCount = 0
    db.rawQuery("SELECT COUNT(*) FROM applied_ops", null).use { c ->
      if (c.moveToFirst()) opCount = c.getInt(0)
    }

    return VaultStats(
      postCount = postCount,
      tagCount = tagCount,
      totalMediaBytes = totalBytes,
      opCount = opCount,
      deviceId = deviceId,
    )
  }

  companion object {
    private const val DB_NAME = "heliotrope_index.db"
    private const val DB_VERSION = 1
    private const val UNSET_TS = Long.MIN_VALUE
  }
}
