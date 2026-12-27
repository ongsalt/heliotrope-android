package lt.ongsa.heliotrope.android.data.autotag

import java.io.File
import java.util.PriorityQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single-worker priority queue for on-device auto-tagging.
 *
 * - Runs at most ONE inference at a time so GPU/NPU memory and thermals stay bounded.
 * - [prioritize] promotes the currently focused image in an Import pager ahead of queued siblings.
 * - Coalesces duplicate `(sha256, modelId)` requests and serves warm hits directly from
 *   [AutoTagPredictionCache] without touching the worker.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoTagInferenceQueue(
  private val predictionCache: AutoTagPredictionCache,
  private val onDiagnostics: (AutoTagDiagnostics) -> Unit = {},
  workerDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) {
  private class QueuedWork(
    val key: String,
    val sha256: String,
    val file: File,
    val tagger: AutoTagger,
    var priority: Int,
    val sequence: Long,
    val deferred: CompletableDeferred<Result<AutoTagPredictionSet>> = CompletableDeferred(),
    var waiters: Int = 1,
  ) : Comparable<QueuedWork> {
    override fun compareTo(other: QueuedWork): Int {
      val pCmp = priority.compareTo(other.priority)
      return if (pCmp != 0) pCmp else sequence.compareTo(other.sequence)
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + workerDispatcher)
  private val mutex = Mutex()
  private val pendingQueue = PriorityQueue<QueuedWork>()
  private val activeByKey = HashMap<String, QueuedWork>()
  private var nextSeq = 0L
  private var workerRunning = false

  fun getCached(sha256: String, modelId: String): AutoTagPredictionSet? =
    predictionCache.get(sha256, modelId)

  /**
   * Promotes a queued job matching `(sha256, modelId)` to the highest priority (lower number = higher).
   */
  suspend fun prioritize(sha256: String, modelId: String, newPriority: Int = 0) {
    val key = workKey(sha256, modelId)
    mutex.withLock {
      val work = activeByKey[key] ?: return
      if (work.priority > newPriority && pendingQueue.remove(work)) {
        work.priority = newPriority
        pendingQueue.add(work)
      }
    }
  }

  /**
   * Enqueues [file] for inference with [tagger] (or returns cached/coalesced result immediately).
   * Cancelling the caller's coroutine decrements waiter count and drops unstarted queued work
   * once zero waiters remain.
   */
  suspend fun runOrGetCached(
    sha256: String,
    file: File,
    tagger: AutoTagger,
    priority: Int = 10,
    forceRefresh: Boolean = false,
  ): Result<AutoTagPredictionSet> {
    if (!forceRefresh) {
      predictionCache.get(sha256, tagger.modelId)?.let { return Result.success(it) }
    }

    val key = workKey(sha256, tagger.modelId)
    val work = mutex.withLock {
      if (!forceRefresh) {
        predictionCache.get(sha256, tagger.modelId)?.let { return Result.success(it) }
      }
      val existing = activeByKey[key]
      if (existing != null) {
        existing.waiters++
        if (priority < existing.priority && pendingQueue.remove(existing)) {
          existing.priority = priority
          pendingQueue.add(existing)
        }
        existing
      } else {
        val created = QueuedWork(
          key = key,
          sha256 = sha256,
          file = file,
          tagger = tagger,
          priority = priority,
          sequence = nextSeq++,
        )
        activeByKey[key] = created
        pendingQueue.add(created)
        if (!workerRunning) {
          workerRunning = true
          scope.launch { drainLoop() }
        }
        created
      }
    }

    return try {
      work.deferred.await()
    } catch (ce: CancellationException) {
      mutex.withLock {
        work.waiters--
        if (work.waiters <= 0 && !work.deferred.isCompleted) {
          if (pendingQueue.remove(work)) {
            activeByKey.remove(key)
            work.deferred.cancel(ce)
          }
        }
      }
      throw ce
    }
  }

  private suspend fun drainLoop() {
    while (true) {
      val next = mutex.withLock {
        val polled = pendingQueue.poll()
        if (polled == null) {
          workerRunning = false
          return
        }
        polled
      }

      val result = runCatching {
        val pred = next.tagger.tagImage(next.file)
        predictionCache.put(next.sha256, pred)
        onDiagnostics(
          AutoTagDiagnostics(
            modelId = pred.modelId,
            backend = pred.accelerator,
            lastInferenceTimeMs = pred.inferenceTimeMs,
          ),
        )
        pred
      }

      mutex.withLock {
        if (activeByKey[next.key] === next) {
          activeByKey.remove(next.key)
        }
      }
      next.deferred.complete(result)
    }
  }

  private fun workKey(sha256: String, modelId: String): String = "${sha256.lowercase()}|$modelId"
}
