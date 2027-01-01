package org.futo.voiceinput

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.futo.voiceinput.backend.SpeechBackend
import org.futo.voiceinput.backend.StreamingSpeechBackend
import org.futo.voiceinput.ml.RunState
import org.futo.voiceinput.recognition.DictationLanguage
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.recognition.RecognitionModelSelection
import org.futo.voiceinput.recognition.RecognitionRuntimeCallbacks
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

private val SLOVAK = DictationLanguage.Slovak
private val ENGLISH = DictationLanguage.English

/**
 * Taps on SK | EN during a recording. Each spoken word is one number in the audio, and a fake model
 * writes it with its own name, so "en1 sk2" shows who heard what, and that nothing is lost or repeated.
 */
@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class LanguageSwitchWhileRecordingTest {
    @get:Rule val folder = TemporaryFolder()
    private val main = newSingleThreadContext("test main")
    private lateinit var session: Session

    @Before fun setUp() = Dispatchers.setMain(main)

    @After fun tearDown() {
        session.lifecycleScope.cancel()
        assertEquals(emptyList<Throwable>(), session.failures)
        // A model used by two threads at once, or after it was closed.
        assertEquals(emptyList<String>(), session.misuse)
        Dispatchers.resetMain()
        main.close()
    }

    @Test fun tinyAsrToTinyAsrAndBack() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1, 2)
        awaitShown("en1 en2")
        tap(SLOVAK)
        say(3, 4)
        awaitShown("en1 en2 sk3 sk4")
        tap(ENGLISH)
        say(5)
        awaitShown("en1 en2 sk3 sk4 en5")
        assertEquals("en1 en2 sk3 sk4 en5", stop())
    }

    @Test fun tinyAsrToParakeetAndBack() = dictation("tinyasr_en", "parakeet_sk") {
        say(1, 2)
        awaitShown("en1 en2")
        tap(SLOVAK)
        say(3, 4)
        awaitLoaded("parakeet_sk")
        tap(ENGLISH)
        say(5)
        awaitShown("en1 en2 sk3 sk4 en5")
        tap(SLOVAK)
        say(6)
        assertEquals("en1 en2 sk3 sk4 en5 sk6", stop())
    }

    @Test fun quickTapsLoseNothing() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1)
        awaitShown("en1")
        tap(SLOVAK)
        tap(ENGLISH)
        say(2)
        tap(SLOVAK)
        say(3)
        tap(ENGLISH)
        tap(SLOVAK)
        say(4)
        val text = stop()
        assertEquals(listOf(1, 2, 3, 4), numbers(text))
        assertTrue(text, text.startsWith("en1 ") && text.endsWith(" sk4"))
    }

    @Test fun tapWhileTheFirstModelLoads() = dictation("tinyasr_en", "tinyasr_sk", holdLoad = true) {
        say(1, 2)
        tap(SLOVAK)
        say(3)
        loadGate.complete(Unit)
        awaitShown("en1 en2 sk3")
        assertEquals("en1 en2 sk3", stop())
    }

    @Test fun tapAndBackWhileTheFirstModelLoads() = dictation("tinyasr_en", "tinyasr_sk", holdLoad = true) {
        say(1)
        tap(SLOVAK)
        say(2)
        tap(ENGLISH)
        say(3)
        loadGate.complete(Unit)
        awaitShown("en1 en2 en3")
        assertEquals("en1 en2 en3", stop())
    }

    @Test fun stopRightAfterTheTap() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1, 2)
        tap(SLOVAK)
        say(3)
        assertEquals("en1 en2 sk3", stop())
    }

    @Test fun speechNobodyHeardGoesToTheNextModel() = dictation("tinyasr_en", "tinyasr_sk") {
        say(0)
        tap(SLOVAK)
        say(1)
        awaitShown("sk1")
        assertEquals("sk1", stop())
    }

    @Test fun editBeforeTheTap() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1, 2)
        awaitShown("en1 en2")
        edit()
        say(3)
        awaitShown("en3")
        tap(SLOVAK)
        say(4)
        awaitShown("en3 sk4")
        assertEquals("en3 sk4", stop())
    }

    @Test fun editAfterTheTap() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1, 2)
        awaitShown("en1 en2")
        tap(SLOVAK)
        say(3)
        awaitShown("en1 en2 sk3")
        edit()
        say(4)
        awaitShown("sk4")
        assertEquals("sk4", stop())
    }

    @Test fun editWhileTheSwitchRuns() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1, 2)
        awaitShown("en1 en2")
        finishGate = CompletableDeferred()
        tap(SLOVAK)
        say(3)
        edit()
        finishGate?.complete(Unit)
        awaitShown("sk3")
        assertEquals("sk3", stop())
    }

    @Test fun editAfterASwitchToParakeet() = dictation("tinyasr_en", "parakeet_sk") {
        say(1, 2)
        awaitShown("en1 en2")
        tap(SLOVAK)
        awaitLoaded("parakeet_sk")
        edit()
        say(3)
        assertEquals("sk3", stop())
    }

    @Test fun textRefusedDuringTheSwitchIsSentAgain() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1)
        awaitShown("en1")
        // The cursor moved: the keyboard refuses the text and freezes what the field shows.
        refuse = true
        say(2)
        tap(SLOVAK)
        awaitLoaded("tinyasr_sk")
        edit()
        refuse = false
        say(3)
        awaitShown("en2 sk3")
        assertEquals("en2 sk3", stop())
    }

    @Test fun editAfterAQuickSwitchBackDoesNotRepeatText() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1)
        awaitShown("en1")
        loadGate = CompletableDeferred()
        tap(SLOVAK)
        awaitLoading("tinyasr_sk")
        say(0, 0)
        tap(ENGLISH)
        loadGate.complete(Unit)
        awaitLoaded("tinyasr_en", loads = 3)
        awaitStreaming()
        edit()
        say(2)
        awaitShown("en2")
        assertEquals("en2", stop())
    }

    @Test fun aFailedStreamIsDecodedAgainAtTheTap() = dictation("tinyasr_en", "tinyasr_sk") {
        say(1)
        awaitShown("en1")
        refuse = true
        say(2)
        failFinish = true
        tap(SLOVAK)
        awaitLoaded("tinyasr_sk")
        failFinish = false
        refuse = false
        say(3)
        awaitShown("en1 en2 sk3")
        assertEquals("en1 en2 sk3", stop())
    }

    @Test fun otherStreamingModelsStayLocked() = dictation("nemotron", "tinyasr_sk") {
        assertFalse(onMain { dictationLanguageSwitchableWhileRecording() })
        assertFalse(onMain { setDictationLanguage(SLOVAK) })
        say(1)
        assertEquals("en1", stop())
    }

    private fun numbers(text: String) = text.split(' ').map { it.drop(2).toInt() }

    private fun dictation(
        english: String, slovak: String, holdLoad: Boolean = false, steps: suspend Session.() -> Unit
    ) = runBlocking {
        val files = folder.root
        session = withContext(Dispatchers.Main) {
            val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this) }
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            Session(owner.lifecycleScope, object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = files
            })
        }
        withTimeout(20_000) {
            session.start(english, slovak, holdLoad)
            // A tap always comes after the first model began to load.
            session.awaitLoading(english)
            session.steps()
        }
    }

    private class Session(
        public override val lifecycleScope: LifecycleCoroutineScope, override val context: Context
    ) : RecordingSession() {
        val failures: MutableList<Throwable> = Collections.synchronizedList(mutableListOf())
        val misuse: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var loadGate = CompletableDeferred<Unit>()
        @Volatile var failFinish = false
        @Volatile private var loading = ""
        @Volatile private var loads = 0
        @Volatile var finishGate: CompletableDeferred<Unit>? = null
        @Volatile var refuse = false
        @Volatile private var shown = ""
        @Volatile private var loaded = ""
        private val final = CompletableDeferred<String>()

        suspend fun start(english: String, slovak: String, holdLoad: Boolean) = onMain {
            if (!holdLoad) loadGate.complete(Unit)
            set("baseSelection", RecognitionModelSelection(english))
            set("sessionSelection", RecognitionModelSelection(english))
            set("installedRoutes", setOf(english, slovak))
            set("routingAvailable", true)
            set("dictationLanguage", ENGLISH)
            set("routingLanguage", "en")
            set("dictationEditing", true)
            set("isRecording", true)
            (get("streamingAudio") as StreamingAudioReplay).reset(enabled = true)
            call("loadModel")
        }

        suspend fun <T> onMain(block: suspend Session.() -> T): T = withContext(Dispatchers.Main) { block() }

        /** A word takes 0.4 s, loud at its start. 0 is silence. */
        suspend fun say(vararg words: Int) = withContext(Dispatchers.Default) {
            for (word in words) {
                val samples = ShortArray(6400).also { it[0] = word.toShort() }
                val append = RecordingSession::class.java.getDeclaredMethod("appendSamples",
                    ShortArray::class.java, Int::class.java, Long::class.java).apply { isAccessible = true }
                append.invoke(this@Session, samples, samples.size, 0L)
            }
        }

        suspend fun tap(language: DictationLanguage) = onMain { assertTrue(setDictationLanguage(language)) }

        /** What the keyboard does for an edit button or a moved cursor: the text in the field stays. */
        suspend fun edit() = onMain { assertTrue(freezeLiveText()) }

        suspend fun awaitShown(text: String) = await(text) { shown }
        suspend fun awaitLoading(runtime: String) = await(runtime) { loading }
        suspend fun awaitLoaded(runtime: String) = await(runtime) { loaded }
        suspend fun awaitLoaded(runtime: String, loads: Int) = await("$runtime $loads") { "$loaded ${this.loads}" }
        suspend fun awaitStreaming() = await("true") { (get("streamingAudio") as StreamingAudioReplay).isEnabled().toString() }

        private suspend fun await(expected: String, actual: () -> String) {
            repeat(500) { if (actual() == expected) return else delay(10) }
            assertEquals(expected, actual())
        }

        suspend fun stop(): String {
            onMain { finishRecognizerIfRecording() }
            return final.await()
        }

        override suspend fun loadRuntime(
            context: Context, selection: RecognitionModelSelection, callbacks: RecognitionRuntimeCallbacks
        ): SpeechBackend {
            loading = selection.runtimeId
            loadGate.await()
            loads++
            loaded = selection.runtimeId
            val name = if (selection.runtimeId.endsWith("_sk")) "sk" else "en"
            return if (selection.runtimeId.startsWith("parakeet")) Offline(name) else Streaming(name)
        }

        private open inner class Offline(private val name: String) : SpeechBackend {
            private val busy = java.util.concurrent.atomic.AtomicBoolean()
            private var closed = false
            protected fun write(samples: FloatArray) = samples.map { (it * 32768).toInt() }.filter { it != 0 }.joinToString(" ") { "$name$it" }
            protected fun <T> alone(use: () -> T): T {
                if (closed) misuse += "$name was used after close"
                if (!busy.compareAndSet(false, true)) misuse += "$name was used by two threads"
                return try { use() } finally { busy.set(false) }
            }
            override suspend fun load(context: Context) = Unit
            override suspend fun transcribe(samples: FloatArray) = alone { write(samples) }
            override suspend fun close() { closed = true }
        }

        private inner class Streaming(name: String) : Offline(name), StreamingSpeechBackend {
            private var heard: MutableList<String>? = null
            private var onPartial: (String) -> Unit = {}
            override fun startStreaming(onPartial: (String) -> Unit, onCatchingUp: (Boolean) -> Unit) {
                check(heard == null) { "Started twice" }
                heard = mutableListOf()
                this.onPartial = onPartial
            }
            override fun acceptAudio(samples: FloatArray) = alone {
                val all = checkNotNull(heard) { "Not started" }
                write(samples).takeIf { it.isNotEmpty() }?.let { all += it }
                if (all.isNotEmpty()) onPartial(all.joinToString(" "))
            }
            override suspend fun finishStreaming(): String {
                finishGate?.await()
                if (failFinish) error("The stream failed")
                return alone { checkNotNull(heard) { "Not started" }.joinToString(" ") }
            }
        }

        private fun field(name: String) = RecordingSession::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun set(name: String, value: Any?) = field(name).set(this, value)
        fun get(name: String): Any? = field(name).get(this)
        fun call(name: String) { RecordingSession::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(this) }

        override fun partialResult(result: String): Boolean {
            if (refuse) return false
            shown = result
            return true
        }
        override fun finished(result: String) = final.complete(result)
        override fun failed(error: Throwable) { failures += error; final.completeExceptionally(error) }
        override fun cancelled() = Unit
        override fun languageDetected(result: String) = Unit
        override fun decodingStatus(status: RunState) = Unit
        override fun loading() = Unit
        override fun needRecognitionModelDownload(model: RecognitionModel) = Unit
        override fun needWhisperModelDownload(models: List<ModelData>) = Unit
        override fun needPermission() = Unit
        override fun permissionRejected() = Unit
        override fun recordingStarted() = Unit
        override fun updateWaveform(bars: List<Pair<Float, Float>>, state: MagnitudeState) = Unit
        override fun processing() = Unit
        override fun cleaning() = Unit
    }
}
