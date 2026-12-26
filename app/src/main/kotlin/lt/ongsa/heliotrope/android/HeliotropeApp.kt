package lt.ongsa.heliotrope.android

import android.app.Application
import android.content.ComponentCallbacks2
import java.io.File
import lt.ongsa.heliotrope.android.data.index.SqliteVaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.remote.defaultSourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.data.storage.SafPortabilityBridge
import lt.ongsa.heliotrope.android.data.storage.ThumbnailDiskCache
import lt.ongsa.heliotrope.android.data.storage.ThumbnailStore
import lt.ongsa.heliotrope.android.data.storage.VaultPortability
import lt.ongsa.heliotrope.android.ui.components.VaultImageCache
import lt.ongsa.heliotrope.android.ui.components.defaultImageMemoryCacheKb

class HeliotropeApp : Application() {
  lateinit var vaultRoot: File
    private set
  lateinit var thumbnailStore: ThumbnailStore
    private set
  lateinit var imageCache: VaultImageCache
    private set
  lateinit var vaultRepository: VaultRepository
    private set
  lateinit var safPortability: SafPortabilityBridge
    private set
  lateinit var sourceExtractors: SourceExtractorRegistry
    private set

  override fun onCreate() {
    super.onCreate()
    vaultRoot = File(filesDir, "vault")
    thumbnailStore = ThumbnailDiskCache(File(cacheDir, "thumbnails"))
    imageCache = VaultImageCache(
      thumbnailStore = thumbnailStore,
      maxMemoryKb = defaultImageMemoryCacheKb(this),
    )
    val opLogStore = OpLogStore(vaultRoot)
    val blobStore = BlobStore(opLogStore.mediaDir)
    val sqliteIndex = SqliteVaultIndex(this)
    val portability = VaultPortability(opLogStore, blobStore, sqliteIndex)

    vaultRepository = VaultRepository(opLogStore, blobStore, sqliteIndex, thumbnailStore)
    safPortability = SafPortabilityBridge(this, opLogStore, blobStore, sqliteIndex, portability)
    sourceExtractors = defaultSourceExtractorRegistry()
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    if (!::imageCache.isInitialized) return
    when {
      level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> imageCache.evictAll()
      level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> imageCache.trimToHalf()
    }
  }
}
