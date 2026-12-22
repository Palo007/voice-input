package org.futo.voiceinput.s1

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

class S1MiniService : Service() {
    // One at a time, so a cancelled job that is still waiting never enters native code.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val activeJob = AtomicReference<Job?>(null)
    private val unloadRunnable = Runnable {
        runCatching { S1MiniNative.unload() }
        stopSelf()
    }

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            S1MiniProtocol.MSG_NORMALIZE -> handleNormalize(message)
            S1MiniProtocol.MSG_CANCEL -> cancelActive()
            S1MiniProtocol.MSG_UNLOAD -> {
                cancelActive()
                scope.launch { unloadRunnable.run() }
            }
            S1MiniProtocol.MSG_BACKENDS -> replyBackends(message)
        }
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun cancelActive() {
        activeJob.getAndSet(null)?.cancel()
        S1MiniNative.cancel()
    }

    private fun handleNormalize(message: Message) {
        val replyTo = message.replyTo ?: return
        val data = message.data
        val requestId = data.getLong(S1MiniProtocol.KEY_REQUEST_ID)
        cancelActive()

        fun replyError(category: String) = runCatching {
            replyTo.send(Message.obtain(null, S1MiniProtocol.MSG_ERROR).apply {
                this.data = Bundle().apply {
                    putLong(S1MiniProtocol.KEY_REQUEST_ID, requestId)
                    putString(S1MiniProtocol.KEY_ERROR_CATEGORY, category)
                }
            })
        }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = S1MiniNative.normalize(
                    nativeLibraryDir = applicationInfo.nativeLibraryDir,
                    modelPath = requireNotNull(data.getString(S1MiniProtocol.KEY_MODEL_PATH)),
                    prompt = requireNotNull(data.getString(S1MiniProtocol.KEY_PROMPT)).toByteArray(),
                    contextSize = data.getInt(S1MiniProtocol.KEY_CONTEXT_SIZE),
                    maxNewTokens = data.getInt(S1MiniProtocol.KEY_MAX_NEW_TOKENS),
                    threads = data.getInt(S1MiniProtocol.KEY_THREADS),
                    runtime = requireNotNull(data.getString(S1MiniProtocol.KEY_RUNTIME))
                )
                replyTo.send(Message.obtain(null, S1MiniProtocol.MSG_RESULT).apply {
                    this.data = Bundle().apply {
                        putLong(S1MiniProtocol.KEY_REQUEST_ID, requestId)
                        putString(S1MiniProtocol.KEY_TEXT, result[0].decodeToString())
                        putString(S1MiniProtocol.KEY_METRICS, result[1].decodeToString())
                    }
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                ensureActive()
                Log.e("S1MiniService", "S1-mini cleanup failed (${error.javaClass.simpleName})")
                replyError(when (error) {
                    is OutOfMemoryError -> "out_of_memory"
                    is IllegalArgumentException -> "invalid_request"
                    is RuntimeException -> error.message
                        ?.takeIf { it.matches(Regex("[a-z0-9_]+")) }
                        ?: "native_failure"
                    else -> "native_failure"
                })
            } finally {
                activeJob.compareAndSet(this.coroutineContext[Job], null)
            }
        }
        // Also answers a client whose job was cancelled before it started.
        job.invokeOnCompletion { if (it is CancellationException) replyError("cancelled") }
        activeJob.set(job)
        job.start()
    }

    private fun replyBackends(message: Message) {
        val replyTo = message.replyTo ?: return
        scope.launch {
            val backends = runCatching {
                S1MiniNative.availableBackends(applicationInfo.nativeLibraryDir)
                    .map { it.decodeToString() }.toTypedArray()
            }.getOrDefault(emptyArray())
            replyTo.send(Message.obtain(null, S1MiniProtocol.MSG_BACKENDS).apply {
                data = Bundle().apply { putStringArray(S1MiniProtocol.KEY_BACKENDS, backends) }
            })
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            cancelActive()
            scope.launch { unloadRunnable.run() }
        }
    }

    override fun onDestroy() {
        cancelActive()
        // Not on the main thread, which would wait for the running cleanup. Cancelling the scope
        // could drop this unload.
        scope.launch { S1MiniNative.unload() }
        super.onDestroy()
    }
}
