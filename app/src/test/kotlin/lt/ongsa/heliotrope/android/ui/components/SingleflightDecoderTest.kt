package lt.ongsa.heliotrope.android.ui.components

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleflightDecoderTest {

  @Test
  fun concurrentCallersShareOneDecode() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val decoder = SingleflightDecoder<String, String>(scope)
      val cache = HashMap<String, String>()
      val decodeCount = AtomicInteger(0)
      val gate = CompletableDeferred<Unit>()
      val started = CompletableDeferred<Unit>()

      val a = async {
        decoder.getOrDecode(
          key = "k1",
          fastLookup = { cache["k1"] },
          onDecoded = { cache["k1"] = it },
          dispatcher = Dispatchers.Default,
        ) {
          decodeCount.incrementAndGet()
          started.complete(Unit)
          gate.await()
          "decoded-value"
        }
      }
      started.await()

      val b = async {
        decoder.getOrDecode(
          key = "k1",
          fastLookup = { cache["k1"] },
          onDecoded = { cache["k1"] = it },
          dispatcher = Dispatchers.Default,
        ) {
          decodeCount.incrementAndGet()
          "should-not-run"
        }
      }

      gate.complete(Unit)
      assertEquals("decoded-value", a.await())
      assertEquals("decoded-value", b.await())
      assertEquals(1, decodeCount.get())
      assertEquals("decoded-value", cache["k1"])
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun cancellingOneOfTwoWaitersKeepsDecodeAliveForSurvivor() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val decoder = SingleflightDecoder<String, String>(scope)
      val gate = CompletableDeferred<Unit>()
      val started = CompletableDeferred<Unit>()
      val joined = CompletableDeferred<Unit>()

      val waiter1 = launch {
        decoder.getOrDecode(
          key = "k2",
          fastLookup = { null },
          onDecoded = {},
          dispatcher = Dispatchers.Default,
        ) {
          started.complete(Unit)
          gate.await()
          "ok"
        }
      }
      started.await()

      val waiter2 = async {
        joined.complete(Unit)
        decoder.getOrDecode(
          key = "k2",
          fastLookup = { null },
          onDecoded = {},
          dispatcher = Dispatchers.Default,
        ) { "unexpected" }
      }
      joined.await()
      // Yield briefly so waiter2 registers in the mutex before waiter1 cancels.
      kotlinx.coroutines.delay(25)
      waiter1.cancel()
      waiter1.join()

      gate.complete(Unit)
      assertEquals("ok", waiter2.await())
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun cancellingLastWaiterCancelsUnderlyingDecode() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val decoder = SingleflightDecoder<String, String>(scope)
      val started = CompletableDeferred<Unit>()
      val cancelled = CompletableDeferred<Boolean>()

      val waiter = launch {
        decoder.getOrDecode(
          key = "k3",
          fastLookup = { null },
          onDecoded = {},
          dispatcher = Dispatchers.Default,
        ) {
          started.complete(Unit)
          try {
            CompletableDeferred<String>().await()
          } finally {
            cancelled.complete(true)
          }
        }
      }
      started.await()
      waiter.cancel()
      waiter.join()

      assertTrue(cancelled.await())
    } finally {
      scope.cancel()
    }
  }
}
