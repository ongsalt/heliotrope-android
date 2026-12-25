package lt.ongsa.heliotrope.android

import android.app.Application
import java.io.File
import lt.ongsa.heliotrope.android.data.index.SqliteVaultIndex
import lt.ongsa.heliotrope.android.data.oplog.OpLogStore
import lt.ongsa.heliotrope.android.data.remote.SourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.remote.defaultSourceExtractorRegistry
import lt.ongsa.heliotrope.android.data.repository.VaultRepository
import lt.ongsa.heliotrope.android.data.storage.BlobStore
import lt.ongsa.heliotrope.android.data.storage.SafPortabilityBridge
import lt.ongsa.heliotrope.android.data.storage.VaultPortability

class HeliotropeApp : Application() {
  lateinit var vaultRoot: File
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
    val opLogStore = OpLogStore(vaultRoot)
    val blobStore = BlobStore(opLogStore.mediaDir)
    val sqliteIndex = SqliteVaultIndex(this)
    val portability = VaultPortability(opLogStore, blobStore, sqliteIndex)

    vaultRepository = VaultRepository(opLogStore, blobStore, sqliteIndex)
    safPortability = SafPortabilityBridge(this, opLogStore, blobStore, sqliteIndex, portability)
    sourceExtractors = defaultSourceExtractorRegistry()
  }
}
