package org.futo.voiceinput.parakeet

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class ParakeetEngineManagerTest {
    /** Runtime ids in the order in which their decoders were closed. */
    private val closed = CopyOnWriteArrayList<String>()

    @After
    fun closeEngines() = runBlocking { ParakeetEngineManager.forceClose() }

    @Test
    fun cancelledColdLoadClosesTheEngine() = runBlocking {
        val loading = CompletableDeferred<Unit>()
        val acquiring = launch {
            ParakeetEngineManager.acquire(host(load = { loading.complete(Unit); awaitCancellation() }), V3)
        }
        loading.await()
        acquiring.cancel()
        acquiring.join()

        assertEquals(listOf(V3), closed)
        assertFalse(ParakeetEngineManager.isWarm())
    }

    @Test
    fun failedPreloadClosesTheEngineAndLetsTheNextUserLoad() = runBlocking {
        val failure = runCatching {
            ParakeetEngineManager.preload(host(load = { error("load failed") }), V3, HOUR)
        }.exceptionOrNull()

        assertEquals("load failed", failure?.message)
        assertEquals(listOf(V3), closed)
        withTimeout(TIMEOUT) { ParakeetEngineManager.acquire(host(), V3) }
        assertEquals(listOf(V3), ParakeetEngineManager.warmRuntimeIds())
    }

    @Test
    fun idleTimerFreesTheEngine() = runBlocking {
        val lease = ParakeetEngineManager.acquire(host(), V3)
        ParakeetEngineManager.release(lease, keepWarm = true, timeoutMs = 1)

        awaitClosed(V3)
        assertFalse(ParakeetEngineManager.isWarm())
    }

    @Test
    fun cancelledTakeoverKeepsTheIdleTimer() = runBlocking {
        val lease = ParakeetEngineManager.acquire(host(), V3)
        ParakeetEngineManager.release(lease, keepWarm = true, timeoutMs = 200)
        val configuring = CompletableDeferred<Unit>()
        val acquiring = launch {
            ParakeetEngineManager.acquire(
                host(configure = { configuring.complete(Unit); awaitCancellation() }), V3)
        }
        configuring.await()
        acquiring.cancel()
        acquiring.join()

        awaitClosed(V3)
    }

    @Test
    fun loadedEngineIsAcquiredDuringAPreloadAndAnotherOneWaits() = runBlocking {
        ParakeetEngineManager.acquire(host(), V3)
        val finishLoad = CompletableDeferred<Unit>()
        val preload = launch(start = CoroutineStart.UNDISPATCHED) {
            ParakeetEngineManager.preload(host(load = { finishLoad.await() }), SLOVAK, HOUR)
        }

        withTimeout(TIMEOUT) { ParakeetEngineManager.acquire(host(), V3) }
        val third = launch(start = CoroutineStart.UNDISPATCHED) {
            ParakeetEngineManager.acquire(host(), ULTRA)
        }
        assertTrue(third.isActive)
        assertEquals(listOf(V3), ParakeetEngineManager.warmRuntimeIds())

        finishLoad.complete(Unit)
        preload.join()
        withTimeout(TIMEOUT) { third.join() }
        // The idle engine makes room, not the one in use.
        assertEquals(listOf(SLOVAK), closed)
        assertEquals(listOf(V3, ULTRA), ParakeetEngineManager.warmRuntimeIds())
    }

    @Test
    fun forceCloseAlsoClosesAnEngineThatIsBeingPreloaded() = runBlocking {
        val finishLoad = CompletableDeferred<Unit>()
        val preload = launch(start = CoroutineStart.UNDISPATCHED) {
            ParakeetEngineManager.preload(host(load = { finishLoad.await() }), SLOVAK, HOUR)
        }
        val forceClose = launch(start = CoroutineStart.UNDISPATCHED) { ParakeetEngineManager.forceClose() }
        assertTrue(forceClose.isActive)

        finishLoad.complete(Unit)
        preload.join()
        withTimeout(TIMEOUT) { forceClose.join() }
        assertEquals(listOf(SLOVAK), closed)
        assertFalse(ParakeetEngineManager.isWarm())
    }

    @Test
    fun preloadClosesTheIdleEngineBeforeItLoads() = runBlocking {
        ParakeetEngineManager.acquire(host(), V3)
        val idle = ParakeetEngineManager.acquire(host(), ULTRA)
        ParakeetEngineManager.release(idle, keepWarm = true, timeoutMs = HOUR)
        var closedBeforeLoad = emptyList<String>()

        ParakeetEngineManager.preload(host(load = { closedBeforeLoad = closed.toList() }), SLOVAK, HOUR)

        assertEquals(listOf(ULTRA), closedBeforeLoad)
        assertEquals(listOf(V3, SLOVAK), ParakeetEngineManager.warmRuntimeIds())
    }

    private suspend fun awaitClosed(runtimeId: String) = withTimeout(TIMEOUT) {
        while (runtimeId !in closed) delay(5)
    }

    private fun host(
        load: suspend ParakeetBackend.() -> Unit = {},
        configure: suspend ParakeetBackend.() -> Unit = {}
    ) = ParakeetEngineHost(capacity = 2, create = ::backend, load = load, configure = configure)

    private fun backend(runtimeId: String): ParakeetBackend {
        val decoder = object : ParakeetDecoder {
            override fun transcribe(samples: FloatArray) = ""
            override fun close() { closed += runtimeId }
        }
        return ParakeetBackend(decoderFactory = { decoder }, decoder = decoder)
    }

    private companion object {
        const val V3 = "parakeet"
        const val ULTRA = "parakeet_ultra"
        const val SLOVAK = "parakeet_sk"
        const val HOUR = 3_600_000L
        const val TIMEOUT = 5_000L
    }
}
