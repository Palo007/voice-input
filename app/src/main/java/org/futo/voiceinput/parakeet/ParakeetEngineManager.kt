package org.futo.voiceinput.parakeet

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.recognition.loadOrCloseOnFailure
import org.futo.voiceinput.settings.PARAKEET_KEEP_TWO_WARM
import org.futo.voiceinput.settings.PARAKEET_KEEP_WARM
import org.futo.voiceinput.settings.getSetting

internal class ParakeetEngineLease(
    internal val id: Long,
    private val backend: ParakeetBackend
) : SpeechBackend {
    override suspend fun load(context: Context) = Unit
    override suspend fun transcribe(samples: FloatArray): String = backend.transcribe(samples)
    override suspend fun close() = Unit
}

/** Runtime ids whose engine is kept loaded between recordings. One at a time, or two with PARAKEET_KEEP_TWO_WARM. */
internal val WARM_PARAKEET_RUNTIMES = OFFLINE_PARAKEET_BACKENDS.keys - "orukeet"

/** What the engine manager needs from Android, so that its tests run without a Context. */
internal class ParakeetEngineHost(
    /** How many engines may be loaded at once. */
    val capacity: Int,
    val create: (runtimeId: String) -> ParakeetBackend,
    val load: suspend ParakeetBackend.() -> Unit,
    val configure: suspend ParakeetBackend.() -> Unit
)

private suspend fun Context.parakeetEngineHost() = ParakeetEngineHost(
    capacity = if (getSetting(PARAKEET_KEEP_WARM) && getSetting(PARAKEET_KEEP_TWO_WARM)) 2 else 1,
    create = { OFFLINE_PARAKEET_BACKENDS.getValue(it)() },
    load = { load(applicationContext) },
    configure = { configure(applicationContext) }
)

/** One loaded engine. Guarded by [ParakeetEngineManager]'s mutex. */
private class WarmEngine(val runtimeId: String, val backend: ParakeetBackend) {
    val leaseIds = mutableSetOf<Long>()
    var unloadJob: Job? = null
    var lastUsedNanos = System.nanoTime()
}

object ParakeetEngineManager {
    private val mutex = Mutex()
    /** One engine by default. With [PARAKEET_KEEP_TWO_WARM], two different runtimes (for SK | EN). */
    private val engines = mutableListOf<WarmEngine>()
    /** Read without the lock by [isWarm] and [warmRuntimeIds]; replaced under the lock. */
    @Volatile private var engineSnapshot: List<String> = emptyList()
    /** The background preload in progress; it loads outside the lock so releases are not delayed. */
    private var preloading: CompletableDeferred<Unit>? = null
    private var nextLeaseId = 0L
    /**
     * Unload timers outlive the screen or keyboard that started them, so an engine is never left
     * loaded because its lifecycle ended first.
     */
    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun publishLocked() { engineSnapshot = engines.map { it.runtimeId } }

    internal suspend fun acquire(context: Context, runtimeId: String): ParakeetEngineLease =
        acquire(context.parakeetEngineHost(), runtimeId)

    internal suspend fun acquire(host: ParakeetEngineHost, runtimeId: String): ParakeetEngineLease {
        while (true) {
            val pending = mutex.withLock {
                val startedAt = System.nanoTime()
                val existing = engines.firstOrNull { it.runtimeId == runtimeId }
                // Loading now would put a third engine next to the one being preloaded.
                if (existing == null) preloading?.let { return@withLock it }
                // Make room first: a second 0.6B engine only loads when two are allowed.
                evictLocked(keep = existing, maxOthers = host.capacity - 1)
                if (existing != null) {
                    host.configure(existing.backend)
                    // Nothing suspends from here on, so a cancelled caller cannot leave the engine without its timer.
                    existing.unloadJob?.cancel()
                    existing.unloadJob = null
                    existing.backend.logEngineAcquired(warm = true, elapsedMs = (System.nanoTime() - startedAt) / 1_000_000)
                    return newLease(existing)
                }
                val loaded = host.create(runtimeId)
                loaded.loadOrCloseOnFailure { host.load(loaded) }
                loaded.logEngineAcquired(warm = false, elapsedMs = (System.nanoTime() - startedAt) / 1_000_000)
                return newLease(WarmEngine(runtimeId, loaded).also { engines += it; publishLocked() })
            }
            pending.await()
        }
    }

    /**
     * Loads [runtimeId] in the background so a later SK | EN switch finds it warm. Does nothing unless
     * two engines are allowed, the runtime is not loaded yet, and loading it would close no engine in use.
     * The engine unloads after [timeoutMs] unless a recording acquires it first.
     */
    internal suspend fun preload(context: Context, runtimeId: String, timeoutMs: Long) =
        preload(context.parakeetEngineHost(), runtimeId, timeoutMs)

    internal suspend fun preload(host: ParakeetEngineHost, runtimeId: String, timeoutMs: Long) {
        if (runtimeId !in WARM_PARAKEET_RUNTIMES || host.capacity < 2) return
        val done = CompletableDeferred<Unit>()
        mutex.withLock {
            if (engines.any { it.runtimeId == runtimeId } || preloading != null) return
            if (engines.size >= 2 && engines.all { it.leaseIds.isNotEmpty() }) return
            evictLocked(keep = null, maxOthers = 1)
            preloading = done
        }
        try {
            // Loads outside the lock: a recording's Stop releases its engine meanwhile without waiting.
            val loaded = host.create(runtimeId)
            loaded.loadOrCloseOnFailure {
                host.load(loaded)
                mutex.withLock {
                    val engine = WarmEngine(runtimeId, loaded).also { engines += it }
                    publishLocked()
                    scheduleUnloadLocked(engine, timeoutMs)
                }
            }
        } finally {
            withContext(NonCancellable) { mutex.withLock { preloading = null } }
            done.complete(Unit)
        }
    }

    private fun newLease(engine: WarmEngine): ParakeetEngineLease {
        val id = ++nextLeaseId
        engine.leaseIds += id
        engine.lastUsedNanos = System.nanoTime()
        return ParakeetEngineLease(id, engine.backend)
    }

    /** Closes engines other than [keep] until at most [maxOthers] remain; idle and least recently used first. */
    private suspend fun evictLocked(keep: WarmEngine?, maxOthers: Int) {
        while (engines.count { it !== keep } > maxOthers.coerceAtLeast(0)) {
            val victim = engines.filter { it !== keep }
                .minWith(compareBy<WarmEngine>({ it.leaseIds.isNotEmpty() }, { it.lastUsedNanos }))
            // A lease still held for it fails with "not loaded" instead of using freed memory.
            closeLocked(victim)
        }
    }

    internal suspend fun release(
        lease: ParakeetEngineLease,
        keepWarm: Boolean,
        timeoutMs: Long = 0L
    ) = mutex.withLock {
        val engine = engines.firstOrNull { lease.id in it.leaseIds } ?: return@withLock
        engine.leaseIds -= lease.id
        engine.lastUsedNanos = System.nanoTime()
        if (engine.leaseIds.isNotEmpty()) return@withLock
        if (!keepWarm) {
            closeLocked(engine)
            return@withLock
        }
        scheduleUnloadLocked(engine, timeoutMs)
    }

    private fun scheduleUnloadLocked(engine: WarmEngine, timeoutMs: Long) {
        engine.unloadJob?.cancel()
        engine.unloadJob = timerScope.launch {
            delay(timeoutMs)
            mutex.withLock {
                if (engine in engines && engine.leaseIds.isEmpty()) closeLocked(engine)
            }
        }
    }

    /** Closes the warm engines, also one that is still being preloaded. With [runtimeId], only that runtime's engine. */
    suspend fun forceClose(runtimeId: String? = null) {
        while (true) {
            val pending = mutex.withLock {
                preloading?.let { return@withLock it }
                engines.filter { runtimeId == null || it.runtimeId == runtimeId }.forEach { closeLocked(it) }
                return
            }
            pending.await()
        }
    }

    private suspend fun closeLocked(engine: WarmEngine) {
        engine.unloadJob?.cancel()
        engine.unloadJob = null
        engine.leaseIds.clear()
        engines.remove(engine)
        publishLocked()
        engine.backend.close()
    }

    fun isWarm(): Boolean = engineSnapshot.isNotEmpty()

    internal fun warmRuntimeIds(): List<String> = engineSnapshot
}

internal suspend fun releaseParakeetRuntime(
    backend: SpeechBackend,
    keepWarm: Boolean,
    timeoutMs: Long
): Boolean {
    val lease = backend as? ParakeetEngineLease ?: return false
    ParakeetEngineManager.release(lease, keepWarm, timeoutMs)
    return true
}

internal suspend fun releaseParakeetArtifacts(runtimeId: String): Boolean {
    if (runtimeId !in WARM_PARAKEET_RUNTIMES) return false
    ParakeetEngineManager.forceClose(runtimeId)
    return true
}
