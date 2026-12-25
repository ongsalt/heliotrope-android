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
import lt.ongsa.heliotrope.android.domain.model.SearchFilter
import lt.ongsa.heliotrope.android.domain.model.SearchQuery
import lt.ongsa.heliotrope.android.domain.model.SortOrder
import lt.ongsa.heliotrope.android.domain.model.TagEntity
import lt.ongsa.heliotrope.android.domain.model.TagNamespace
import lt.ongsa.heliotrope.android.domain.model.TagWithCount
import lt.ongsa.heliotrope.android.domain.model.VaultStats
import lt.ongsa.heliotrope.android.domain.util.legacyTagId
import lt.ongsa.heliotrope.android.domain.util.normalizeTagName

/**
 * Rebuildable SQLite derived index (v2) with first-class `tags` entities, `tag_aliases`,
 * and `post_tags` keyed by immutable `tag_id` for lossless renames, re-namespacing, and aliases.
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
    // SQLite is purely derived from ops/*.jsonl; drop and let VaultRepository replay automatically.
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
        import_method TEXT,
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
        id TEXT PRIMARY KEY,
        namespace TEXT NOT NULL,
        name TEXT NOT NULL,
        meta_ts INTEGER NOT NULL,
        meta_op_id TEXT NOT NULL,
        deleted_at INTEGER,
        state_ts INTEGER NOT NULL,
        state_op_id TEXT NOT NULL
      )
      """.trimIndent(),
    )

    db.execSQL(
      """
      CREATE TABLE tag_aliases (
        tag_id TEXT NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
        alias TEXT NOT NULL,
        is_active INTEGER NOT NULL,
        updated_ts INTEGER NOT NULL,
        updated_op_id TEXT NOT NULL,
        PRIMARY KEY(tag_id, alias)
      )
      """.trimIndent(),
    )

    db.execSQL(
      """
      CREATE TABLE post_tags (
        post_sha256 TEXT NOT NULL REFERENCES posts(sha256) ON DELETE CASCADE,
        tag_id TEXT NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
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
    db.execSQL("CREATE INDEX idx_tags_ns_name ON tags(deleted_at, namespace, name)")
    db.execSQL("CREATE INDEX idx_tags_name ON tags(deleted_at, name)")
    db.execSQL("CREATE INDEX idx_tag_aliases_lookup ON tag_aliases(alias, is_active, tag_id)")
    db.execSQL("CREATE INDEX idx_post_tags_lookup ON post_tags(tag_id, is_active, post_sha256)")
    db.execSQL("CREATE INDEX idx_post_tags_post ON post_tags(post_sha256, is_active)")
    db.execSQL("CREATE INDEX idx_post_sources_post ON post_sources(post_sha256, is_active)")
  }

  private fun dropSchema(db: SQLiteDatabase) {
    db.execSQL("DROP TABLE IF EXISTS post_tags")
    db.execSQL("DROP TABLE IF EXISTS tag_aliases")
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
      db.execSQL("DELETE FROM tag_aliases")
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

  private fun applySingleOp(db: SQLiteDatabase, op: VaultOp) {
    when (op.type) {
      VaultOpType.TAG_UPSERT -> applyTagUpsert(db, op)
      VaultOpType.TAG_DELETE -> applyTagDelete(db, op)
      VaultOpType.TAG_ALIAS_ADD -> applyTagAlias(db, op, wantActive = true)
      VaultOpType.TAG_ALIAS_REMOVE -> applyTagAlias(db, op, wantActive = false)
      VaultOpType.POST_UPSERT,
      VaultOpType.POST_DELETE,
      VaultOpType.POST_SET_NOTE,
      VaultOpType.POST_TAG_ADD,
      VaultOpType.POST_TAG_REMOVE,
      VaultOpType.POST_SOURCE_ADD,
      VaultOpType.POST_SOURCE_REMOVE,
      -> applyPostOp(db, op)
    }
  }

  private fun ensureTagPlaceholder(db: SQLiteDatabase, id: String, namespace: String = TagNamespace.GENERAL.key, name: String = "") {
    val cv = ContentValues().apply {
      put("id", id)
      put("namespace", namespace)
      put("name", name)
      put("meta_ts", UNSET_TS)
      put("meta_op_id", "")
      putNull("deleted_at")
      put("state_ts", UNSET_TS)
      put("state_op_id", "")
    }
    db.insertWithOnConflict("tags", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
  }

  private fun applyTagUpsert(db: SQLiteDatabase, op: VaultOp) {
    val id = op.tagId?.takeIf { it.isNotBlank() } ?: return
    val norm = op.tagName?.let(::normalizeTagName)?.takeIf { it.isNotEmpty() } ?: return
    val ns = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)
    ensureTagPlaceholder(db, id, ns.key, norm)

    var curMetaTs = UNSET_TS
    var curMetaOpId = ""
    var curStateTs = UNSET_TS
    var curStateOpId = ""
    db.rawQuery(
      "SELECT meta_ts, meta_op_id, state_ts, state_op_id FROM tags WHERE id = ?",
      arrayOf(id),
    ).use { c ->
      if (c.moveToFirst()) {
        curMetaTs = c.getLong(0)
        curMetaOpId = c.getString(1)
        curStateTs = c.getLong(2)
        curStateOpId = c.getString(3)
      }
    }

    val cv = ContentValues()
    if (isNewerStamp(op.ts, op.opId, curMetaTs, curMetaOpId)) {
      cv.put("namespace", ns.key)
      cv.put("name", norm)
      cv.put("meta_ts", op.ts)
      cv.put("meta_op_id", op.opId)
    }
    if (isNewerStamp(op.ts, op.opId, curStateTs, curStateOpId)) {
      cv.putNull("deleted_at")
      cv.put("state_ts", op.ts)
      cv.put("state_op_id", op.opId)
    }
    if (cv.size() > 0) {
      db.update("tags", cv, "id = ?", arrayOf(id))
    }
  }

  private fun applyTagDelete(db: SQLiteDatabase, op: VaultOp) {
    val id = op.tagId?.takeIf { it.isNotBlank() } ?: return
    ensureTagPlaceholder(db, id)

    var curStateTs = UNSET_TS
    var curStateOpId = ""
    db.rawQuery("SELECT state_ts, state_op_id FROM tags WHERE id = ?", arrayOf(id)).use { c ->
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
      db.update("tags", cv, "id = ?", arrayOf(id))
    }
  }

  private fun applyTagAlias(db: SQLiteDatabase, op: VaultOp, wantActive: Boolean) {
    val id = op.tagId?.takeIf { it.isNotBlank() } ?: return
    val normAlias = op.alias?.let(::normalizeTagName)?.takeIf { it.isNotEmpty() } ?: return
    ensureTagPlaceholder(db, id)

    var existing = false
    var curTs = UNSET_TS
    var curOpId = ""
    db.rawQuery(
      "SELECT updated_ts, updated_op_id FROM tag_aliases WHERE tag_id = ? AND alias = ?",
      arrayOf(id, normAlias),
    ).use { c ->
      if (c.moveToFirst()) {
        existing = true
        curTs = c.getLong(0)
        curOpId = c.getString(1)
      }
    }

    if (!existing || isNewerStamp(op.ts, op.opId, curTs, curOpId)) {
      val cv = ContentValues().apply {
        put("tag_id", id)
        put("alias", normAlias)
        put("is_active", if (wantActive) 1 else 0)
        put("updated_ts", op.ts)
        put("updated_op_id", op.opId)
      }
      db.insertWithOnConflict("tag_aliases", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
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
      put("import_method", op.importMethod)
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

  private fun applyPostOp(db: SQLiteDatabase, op: VaultOp) {
    if (op.postSha256.isBlank()) return
    ensurePostRowExists(db, op)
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
      else -> Unit
    }
  }

  private fun applyPostUpsert(db: SQLiteDatabase, op: VaultOp) {
    var curCreated = 0L
    var curOrigName: String? = null
    var curImportMethod: String? = null
    var curStateTs = UNSET_TS
    var curStateOpId = ""

    db.rawQuery(
      "SELECT created_at, original_filename, import_method, state_ts, state_op_id FROM posts WHERE sha256 = ?",
      arrayOf(op.postSha256),
    ).use { c ->
      if (c.moveToFirst()) {
        curCreated = c.getLong(0)
        curOrigName = if (c.isNull(1)) null else c.getString(1)
        curImportMethod = if (c.isNull(2)) null else c.getString(2)
        curStateTs = c.getLong(3)
        curStateOpId = c.getString(4)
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
    if (op.importMethod != null && curImportMethod == null) {
      cv.put("import_method", op.importMethod)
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
    db.rawQuery("SELECT state_ts, state_op_id FROM posts WHERE sha256 = ?", arrayOf(op.postSha256)).use { c ->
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
    db.rawQuery("SELECT note_ts, note_op_id FROM posts WHERE sha256 = ?", arrayOf(op.postSha256)).use { c ->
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

  private fun resolveTagIdForPostOp(db: SQLiteDatabase, op: VaultOp): String? {
    val explicitId = op.tagId?.takeIf { it.isNotBlank() }
    if (explicitId != null) {
      ensureTagPlaceholder(db, explicitId)
      if (!op.tagName.isNullOrBlank()) {
        val norm = normalizeTagName(op.tagName)
        if (norm.isNotEmpty()) {
          val ns = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)
          db.execSQL(
            "UPDATE tags SET namespace = ?, name = ?, meta_ts = ?, meta_op_id = ?, state_ts = ?, state_op_id = ? WHERE id = ? AND state_ts = ?",
            arrayOf<Any>(ns.key, norm, op.ts, op.opId, op.ts, op.opId, explicitId, UNSET_TS),
          )
        }
      }
      return explicitId
    }

    // Legacy v1 compatibility (POST_TAG_ADD without tagId)
    val rawName = op.tagName ?: return null
    val norm = normalizeTagName(rawName).takeIf { it.isNotEmpty() } ?: return null
    val ns = TagNamespace.fromExactKey(op.tagNamespace ?: TagNamespace.GENERAL.key)
    val legId = legacyTagId(ns, norm)
    val cv = ContentValues().apply {
      put("id", legId)
      put("namespace", ns.key)
      put("name", norm)
      put("meta_ts", UNSET_TS + 1)
      put("meta_op_id", "")
      putNull("deleted_at")
      put("state_ts", UNSET_TS + 1)
      put("state_op_id", "")
    }
    db.insertWithOnConflict("tags", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    return legId
  }

  private fun applyPostTag(db: SQLiteDatabase, op: VaultOp, wantActive: Boolean) {
    val tagId = resolveTagIdForPostOp(db, op) ?: return

    var existing = false
    var curTs = UNSET_TS
    var curOpId = ""
    db.rawQuery(
      "SELECT updated_ts, updated_op_id FROM post_tags WHERE post_sha256 = ? AND tag_id = ?",
      arrayOf(op.postSha256, tagId),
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

  override fun searchPosts(query: SearchQuery): List<PostSummary> {
    val db = readableDatabase
    val orderSql = when (query.sortOrder) {
      SortOrder.NEWEST -> "p.created_at DESC, p.sha256 ASC"
      SortOrder.OLDEST -> "p.created_at ASC, p.sha256 ASC"
    }

    val filterTagIdSets = query.filters.map { filter ->
      when (filter) {
        is SearchFilter.ByTag -> {
          if (getTagById(filter.tag.id) != null) listOf(filter.tag.id) else emptyList()
        }
        is SearchFilter.ByTerm -> {
          findTagsMatchingTerm(filter.term, filter.namespace).map { it.id }
        }
      }
    }
    if (filterTagIdSets.any { it.isEmpty() }) return emptyList()

    val whereBuilder = StringBuilder("p.deleted_at IS NULL AND p.state_ts > ?")
    val args = ArrayList<String>().apply { add(UNSET_TS.toString()) }

    for (tagIds in filterTagIdSets) {
      val placeholders = tagIds.joinToString(",") { "?" }
      whereBuilder.append(
        """
        AND EXISTS (
          SELECT 1 FROM post_tags pt
          INNER JOIN tags t ON t.id = pt.tag_id
          WHERE pt.post_sha256 = p.sha256
            AND pt.is_active = 1
            AND t.deleted_at IS NULL
            AND pt.tag_id IN ($placeholders)
        )
        """.trimIndent().prependIndent(" "),
      )
      args.addAll(tagIds)
    }

    val out = ArrayList<PostSummary>()
    db.rawQuery(
      """
      SELECT p.sha256, p.mime_type, p.extension, p.width, p.height, p.file_size, p.created_at, p.updated_at
      FROM posts p
      WHERE $whereBuilder
      ORDER BY $orderSql
      """.trimIndent(),
      args.toTypedArray(),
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

  override fun getPostDetail(sha256: String): PostDetail? {
    val db = readableDatabase
    var mime = ""
    var ext = ""
    var width = 0
    var height = 0
    var fileSize = 0L
    var origName: String? = null
    var importMethod: String? = null
    var note: String? = null
    var createdAt = 0L
    var updatedAt = 0L

    db.rawQuery(
      """
      SELECT mime_type, extension, width, height, file_size, original_filename, import_method, note, created_at, updated_at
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
      importMethod = if (c.isNull(6)) null else c.getString(6)
      note = if (c.isNull(7)) null else c.getString(7)
      createdAt = c.getLong(8)
      updatedAt = c.getLong(9)
    }

    val tagRows = ArrayList<Triple<String, TagNamespace, String>>()
    db.rawQuery(
      """
      SELECT t.id, t.namespace, t.name
      FROM tags t
      INNER JOIN post_tags pt ON pt.tag_id = t.id
      WHERE pt.post_sha256 = ? AND pt.is_active = 1 AND t.deleted_at IS NULL AND t.state_ts > ? AND t.name != ''
      """.trimIndent(),
      arrayOf(sha256, UNSET_TS.toString()),
    ).use { c ->
      while (c.moveToNext()) {
        tagRows.add(Triple(c.getString(0), TagNamespace.fromExactKey(c.getString(1)), c.getString(2)))
      }
    }

    val aliasesByTagId = loadActiveAliasesMap(db, tagRows.map { it.first })
    val tags = tagRows.map { (id, ns, name) ->
      TagEntity(id = id, namespace = ns, name = name, aliases = aliasesByTagId[id].orEmpty())
    }.sorted()

    val sources = ArrayList<String>()
    db.rawQuery(
      "SELECT url FROM post_sources WHERE post_sha256 = ? AND is_active = 1 ORDER BY url ASC",
      arrayOf(sha256),
    ).use { c ->
      while (c.moveToNext()) sources.add(c.getString(0))
    }

    return PostDetail(
      sha256 = sha256,
      mimeType = mime,
      extension = ext,
      width = width,
      height = height,
      fileSize = fileSize,
      originalFilename = origName,
      importMethod = importMethod,
      note = note,
      createdAt = createdAt,
      updatedAt = updatedAt,
      tags = tags,
      sources = sources,
    )
  }

  override fun hasActivePost(sha256: String): Boolean {
    val db = readableDatabase
    db.rawQuery(
      "SELECT 1 FROM posts WHERE sha256 = ? AND deleted_at IS NULL AND state_ts > ? LIMIT 1",
      arrayOf(sha256, UNSET_TS.toString()),
    ).use { c -> return c.moveToFirst() }
  }

  override fun getTagById(tagId: String): TagEntity? {
    val db = readableDatabase
    db.rawQuery(
      "SELECT id, namespace, name FROM tags WHERE id = ? AND deleted_at IS NULL AND state_ts > ? AND name != ''",
      arrayOf(tagId, UNSET_TS.toString()),
    ).use { c ->
      if (!c.moveToFirst()) return null
      val id = c.getString(0)
      val ns = TagNamespace.fromExactKey(c.getString(1))
      val name = c.getString(2)
      val aliases = loadActiveAliasesMap(db, listOf(id))[id].orEmpty()
      return TagEntity(id = id, namespace = ns, name = name, aliases = aliases)
    }
  }

  override fun findTagByExact(namespace: TagNamespace, name: String): TagEntity? {
    val norm = normalizeTagName(name)
    if (norm.isEmpty()) return null
    val db = readableDatabase
    db.rawQuery(
      "SELECT id FROM tags WHERE namespace = ? AND name = ? AND deleted_at IS NULL AND state_ts > ? LIMIT 1",
      arrayOf(namespace.key, norm, UNSET_TS.toString()),
    ).use { c ->
      if (!c.moveToFirst()) return null
      return getTagById(c.getString(0))
    }
  }

  override fun findTagsMatchingTerm(term: String, namespace: TagNamespace?): List<TagEntity> {
    val norm = normalizeTagName(term)
    if (norm.isEmpty()) return emptyList()
    val db = readableDatabase

    val args = ArrayList<String>().apply {
      add(UNSET_TS.toString())
      add(UNSET_TS.toString())
      add(norm)
      add(norm)
      if (namespace != null) add(namespace.key)
    }
    val nsClause = if (namespace != null) "AND t.namespace = ?" else ""

    val rows = ArrayList<Pair<TagEntity, Int>>()
    val idMeta = ArrayList<Triple<String, TagNamespace, String>>()
    val counts = HashMap<String, Int>()
    db.rawQuery(
      """
      SELECT t.id, t.namespace, t.name,
        (SELECT COUNT(*) FROM post_tags pt
         INNER JOIN posts p ON p.sha256 = pt.post_sha256
         WHERE pt.tag_id = t.id AND pt.is_active = 1 AND p.deleted_at IS NULL AND p.state_ts > ?) AS cnt
      FROM tags t
      WHERE t.deleted_at IS NULL AND t.state_ts > ? AND t.name != ''
        AND (
          t.name = ?
          OR EXISTS (SELECT 1 FROM tag_aliases ta WHERE ta.tag_id = t.id AND ta.is_active = 1 AND ta.alias = ?)
        )
        $nsClause
      """.trimIndent(),
      args.toTypedArray(),
    ).use { c ->
      while (c.moveToNext()) {
        val id = c.getString(0)
        idMeta.add(Triple(id, TagNamespace.fromExactKey(c.getString(1)), c.getString(2)))
        counts[id] = c.getInt(3)
      }
    }

    val aliasesById = loadActiveAliasesMap(db, idMeta.map { it.first })
    for ((id, ns, name) in idMeta) {
      rows.add(TagEntity(id, ns, name, aliasesById[id].orEmpty()) to (counts[id] ?: 0))
    }

    return rows
      .sortedWith(
        compareByDescending<Pair<TagEntity, Int>> { it.first.name == norm }
          .thenByDescending { it.second }
          .thenBy { it.first },
      )
      .map { it.first }
  }

  override fun getPostShasForTag(tagId: String): List<String> {
    val db = readableDatabase
    val out = ArrayList<String>()
    db.rawQuery(
      """
      SELECT pt.post_sha256
      FROM post_tags pt
      INNER JOIN posts p ON p.sha256 = pt.post_sha256
      WHERE pt.tag_id = ? AND pt.is_active = 1 AND p.deleted_at IS NULL AND p.state_ts > ?
      """.trimIndent(),
      arrayOf(tagId, UNSET_TS.toString()),
    ).use { c ->
      while (c.moveToNext()) out.add(c.getString(0))
    }
    return out
  }

  override fun getAllTagsWithCounts(
    namespace: TagNamespace?,
    filterQuery: String?,
    includeUnused: Boolean,
  ): List<TagWithCount> {
    val db = readableDatabase
    val args = ArrayList<String>().apply {
      add(UNSET_TS.toString())
      add(UNSET_TS.toString())
      if (namespace != null) add(namespace.key)
    }
    val nsClause = if (namespace != null) "AND t.namespace = ?" else ""

    val rawRows = ArrayList<Pair<Triple<String, TagNamespace, String>, Int>>()
    db.rawQuery(
      """
      SELECT t.id, t.namespace, t.name,
        (SELECT COUNT(*) FROM post_tags pt
         INNER JOIN posts p ON p.sha256 = pt.post_sha256
         WHERE pt.tag_id = t.id AND pt.is_active = 1 AND p.deleted_at IS NULL AND p.state_ts > ?) AS cnt
      FROM tags t
      WHERE t.deleted_at IS NULL AND t.state_ts > ? AND t.name != ''
        $nsClause
      """.trimIndent(),
      args.toTypedArray(),
    ).use { c ->
      while (c.moveToNext()) {
        val cnt = c.getInt(3)
        if (!includeUnused && cnt == 0) continue
        rawRows.add(Triple(c.getString(0), TagNamespace.fromExactKey(c.getString(1)), c.getString(2)) to cnt)
      }
    }

    val aliasesById = loadActiveAliasesMap(db, rawRows.map { it.first.first })
    val needle = filterQuery?.trim()?.lowercase().orEmpty()

    return rawRows
      .mapNotNull { (meta, cnt) ->
        val entity = TagEntity(meta.first, meta.second, meta.third, aliasesById[meta.first].orEmpty())
        if (needle.isEmpty()) {
          TagWithCount(entity, cnt, matchedAlias = null)
        } else {
          val exactName = entity.name == needle || entity.qualified == needle
          val exactAlias = entity.aliases.firstOrNull { it == needle }
          val partialName = entity.name.contains(needle) || entity.qualified.contains(needle)
          val partialAlias = entity.aliases.firstOrNull { it.contains(needle) }
          when {
            exactName -> TagWithCount(entity, cnt, matchedAlias = null)
            exactAlias != null -> TagWithCount(entity, cnt, matchedAlias = exactAlias)
            partialName -> TagWithCount(entity, cnt, matchedAlias = null)
            partialAlias != null -> TagWithCount(entity, cnt, matchedAlias = partialAlias)
            else -> null
          }
        }
      }
      .sortedWith(
        compareByDescending<TagWithCount> { needle.isNotEmpty() && (it.tag.name == needle || it.matchedAlias == needle) }
          .thenByDescending { needle.isNotEmpty() && (it.tag.name.startsWith(needle) || it.matchedAlias?.startsWith(needle) == true) }
          .thenByDescending { it.postCount }
          .thenBy { it.tag },
      )
  }

  override fun suggestTags(rawPrefix: String, limit: Int): List<TagWithCount> {
    val trimmed = rawPrefix.trim().lowercase()
    if (trimmed.isEmpty()) {
      return getAllTagsWithCounts(includeUnused = true).take(limit)
    }
    val colonIdx = trimmed.indexOf(':')
    return if (colonIdx > 0) {
      val ns = TagNamespace.fromKeyOrShorthand(trimmed.substring(0, colonIdx))
      val namePart = normalizeTagName(trimmed.substring(colonIdx + 1))
      if (ns != null) {
        getAllTagsWithCounts(namespace = ns, filterQuery = namePart, includeUnused = true).take(limit)
      } else {
        getAllTagsWithCounts(filterQuery = trimmed, includeUnused = true).take(limit)
      }
    } else {
      getAllTagsWithCounts(filterQuery = normalizeTagName(trimmed), includeUnused = true).take(limit)
    }
  }

  override fun getAllActiveTagsForExport(): List<TagEntity> =
    getAllTagsWithCounts(includeUnused = true).map { it.tag }.sorted()

  override fun getAllActivePostsForExport(): List<PostDetail> =
    searchPosts(SearchQuery(sortOrder = SortOrder.NEWEST)).mapNotNull { getPostDetail(it.sha256) }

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
      "SELECT COUNT(*) FROM tags WHERE deleted_at IS NULL AND state_ts > ? AND name != ''",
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

  private fun loadActiveAliasesMap(db: SQLiteDatabase, tagIds: List<String>): Map<String, List<String>> {
    if (tagIds.isEmpty()) return emptyMap()
    val result = HashMap<String, MutableList<String>>()
    // Chunk to stay safely below SQLite's max bind-parameter limit.
    for (chunk in tagIds.chunked(400)) {
      val placeholders = chunk.joinToString(",") { "?" }
      db.rawQuery(
        "SELECT tag_id, alias FROM tag_aliases WHERE is_active = 1 AND tag_id IN ($placeholders) ORDER BY alias ASC",
        chunk.toTypedArray(),
      ).use { c ->
        while (c.moveToNext()) {
          result.getOrPut(c.getString(0)) { ArrayList() }.add(c.getString(1))
        }
      }
    }
    return result
  }

  companion object {
    private const val DB_NAME = "heliotrope_index.db"
    private const val DB_VERSION = 3
    private const val UNSET_TS = Long.MIN_VALUE
  }
}
