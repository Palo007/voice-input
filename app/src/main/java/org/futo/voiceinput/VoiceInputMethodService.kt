package org.futo.voiceinput

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.coroutineScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.futo.voiceinput.commands.FieldKind
import org.futo.voiceinput.commands.FieldProfile
import org.futo.voiceinput.commands.LastDictationMemory
import org.futo.voiceinput.commands.VoiceCommandMappings
import org.futo.voiceinput.commands.VoiceCommandOptions
import org.futo.voiceinput.recognition.NearbyText
import org.futo.voiceinput.settings.STOP_DICTATION_ON_FOCUS_LOSS
import org.futo.voiceinput.settings.VOICE_COMMAND_MAPPINGS
import org.futo.voiceinput.settings.VOICE_COMMANDS_DESTRUCTIVE
import org.futo.voiceinput.settings.VOICE_COMMANDS_ENABLED
import org.futo.voiceinput.settings.getSetting
import org.futo.voiceinput.downloader.startRecognitionModelDownloadActivity
import org.futo.voiceinput.recognition.RecognitionModel
import org.futo.voiceinput.settings.pages.ConditionalUnpaidNoticeInVoiceInputWindow
import org.futo.voiceinput.theme.UixThemeAuto
import org.futo.voiceinput.updates.scheduleUpdateCheckingJob

val SupportsNavbarExtension = Build.VERSION.SDK_INT >= 28

@Composable
fun navBarHeight(): Dp = with(LocalDensity.current) {
    if(SupportsNavbarExtension) {
        WindowInsets.systemBars.getBottom(this).toDp()
    } else {
        0.dp
    }
}


@Composable
fun RecognizerInputMethodWindow(switchBack: (() -> Unit)? = null, allowClick: Boolean = false, onPauseVAD: (Boolean) -> Unit = { }, onFinish: () -> Unit = { }, content: @Composable ColumnScope.() -> Unit) {
    UixThemeAuto(false) {
        Surface(
            modifier = Modifier
                .recognizerSurfaceClickable(disabled = !allowClick, onPauseVAD = onPauseVAD, onFinish = onFinish)
                .fillMaxWidth()
                .wrapContentHeight()
                .testTag("ime-panel"),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                ConditionalUnpaidNoticeInVoiceInputWindow(switchBack)
                Row(Modifier.fillMaxWidth().weight(1f, fill = false), verticalAlignment = Alignment.Top) {
                    val closeWidth = 48.dp
                    Column(Modifier.weight(1f)) {
                        CompositionLocalProvider(LocalDictationTrailingInset provides
                            if (switchBack != null) closeWidth else 0.dp) { content() }
                    }
                    if (switchBack != null) {
                        IconButton(onClick = switchBack, modifier = Modifier.size(closeWidth)) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.cancel),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                Spacer(Modifier.height(navBarHeight()))
            }
        }
    }
}


class VoiceInputMethodService : InputMethodService(), LifecycleOwner, SavedStateRegistryOwner {
    private val mSavedStateRegistryController = SavedStateRegistryController.create(this)

    override val savedStateRegistry: SavedStateRegistry
        get() = mSavedStateRegistryController.savedStateRegistry

    private val mLifecycleRegistry = LifecycleRegistry(this)

    override val lifecycle
        get() = mLifecycleRegistry

    private fun handleLifecycleEvent(event: Lifecycle.Event) =
        mLifecycleRegistry.handleLifecycleEvent(event)

    private val inputMethodManager: InputMethodManager
        get() = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    override fun onCreate() {
        super.onCreate()
        mSavedStateRegistryController.performRestore(null)
        handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        scheduleUpdateCheckingJob(applicationContext)
        ContextCompat.registerReceiver(
            this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private val recognizer = object : RecognizerView() {
        override val liveBenchmarkSession get() = org.futo.voiceinput.benchmark.LiveBenchmark.forEntry(
            "ime", currentInputEditorInfo?.packageName == packageName)
        override val compact: Boolean = true
        override fun probeKeyboardLanguage() = org.futo.voiceinput.diagnostics.KeyboardLanguageProbe
            .fromInputMethod(this@VoiceInputMethodService, currentInputEditorInfo)
        override fun textBeforeCursor(maxChars: Int, withSelection: Boolean): CharSequence? =
            currentInputConnection?.let { before(it, maxChars, withSelection) }
        override fun textAfterCursor(maxChars: Int): CharSequence? =
            currentInputConnection?.let { after(it, maxChars) }
        override fun nearbyTextReader(): (() -> NearbyText?)? {
            // Taken now: later the current connection may belong to another, private field.
            val connection = currentInputConnection ?: return null
            return {
                before(connection, NearbyText.MAX_BEFORE, withSelection = true)?.let {
                    NearbyText(it.toString(), after(connection, NearbyText.MAX_AFTER)?.toString().orEmpty())
                }
            }
        }
        private fun before(connection: InputConnection, maxChars: Int, withSelection: Boolean): CharSequence? = runCatching {
            val before = connection.getTextBeforeCursor(maxChars, 0)
            val selected = if (withSelection && before != null) connection.getSelectedText(0) else null
            if (selected.isNullOrEmpty()) before else "$before$selected".takeLast(maxChars)
        }.getOrNull()
        private fun after(connection: InputConnection, maxChars: Int): CharSequence? =
            runCatching { connection.getTextAfterCursor(maxChars, 0) }.getOrNull()
        override val context: Context
            get() = this@VoiceInputMethodService
        override val lifecycleScope: LifecycleCoroutineScope
            get() = this@VoiceInputMethodService.lifecycle.coroutineScope

        /** Outlives the input view, which Android creates again after a configuration change. */
        var currentContent by mutableStateOf<@Composable () -> Unit>({ })
            private set
        override fun setContent(content: @Composable () -> Unit) {
            currentContent = content
        }

        /** The last [onCancel] switched to the previous keyboard. */
        var switchedBack = false
            private set

        override fun onCancel() {
            switchedBack = false
            inputSession.cancel()
            val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToPreviousInputMethod()
            } else {
                inputMethodManager.switchToLastInputMethod(window.window!!.attributes.token)
            }
            // Without a previous keyboard, close; otherwise the panel would stay open with nothing running.
            if (!switched) requestHideSelf(0)
            switchedBack = switched
        }

        override val privateTarget: Boolean
            get() = currentInputEditorInfo?.let { FieldProfile.from(it.inputType, it.imeOptions).isPrivate } ?: false

        override fun sendResult(result: String): Boolean {
            if (inputSession.insertion?.finish(result, commandLanguage) != true) return false
            runCatching { onCancel() }.onFailure {
                org.futo.voiceinput.diagnostics.AppDiagnostics.event(
                    org.futo.voiceinput.diagnostics.DiagnosticEvent.KEYBOARD_SWITCH_FAILED, error = it)
            }
            return true
        }

        override fun sendPartialResult(result: String): Boolean {
            return inputSession.insertion?.partial(result, commandLanguage) ?: false
        }

        override val supportsDictationEditing: Boolean = true

        override fun applyDictationEdit(edit: DictationEdit, committed: () -> Unit): Boolean =
            inputSession.insertion?.edit(edit, committed) ?: false

        override fun requestPermission() {
            // We can't ask for permission from a service
            // TODO: We could launch an activity and request it that way

            permissionResultRejected()
        }

        override fun requestRecognitionModelDownload(model: RecognitionModel) {
            this@VoiceInputMethodService.startRecognitionModelDownloadActivity(model)
            onCancel()
        }

        override fun requestWhisperModelDownload(models: List<ModelData>) {
            this@VoiceInputMethodService.startModelDownloadActivity(models)
            onCancel()
        }

        @Composable
        override fun Window(onClose: () -> Unit, allowClick: Boolean, onPauseVAD: (Boolean) -> Unit, onFinish: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
            RecognizerInputMethodWindow(switchBack = onClose, onPauseVAD = onPauseVAD, onFinish = onFinish, allowClick = allowClick) {
                content()
            }
        }
    }

    private fun setOwners() {
        val decorView = window.window?.decorView
        decorView?.setViewTreeLifecycleOwner(this)
        decorView?.setViewTreeSavedStateRegistryOwner(this)

        // A tap outside the keyboard arrives as ACTION_OUTSIDE on the decor view; the tap itself
        // still goes to the app underneath.
        window.window?.addFlags(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        decorView?.setOnTouchListener { _, event ->
            if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return@setOnTouchListener false
            onTapOutside()
            // Consumed, so the dialog never treats it as a cancelling outside touch.
            true
        }
    }

    override fun onCreateInputView(): View {
        // The input view is the main view where the user inputs text via keyclicks, handwriting,
        // gestures, or in this case there is a voice input menu.
        setOwners()
        updateNavigationBarVisibility()
        return ComposeView(this).apply { setContent { recognizer.currentContent() } }
    }

    private fun updateNavigationBarVisibility() {
        if(SupportsNavbarExtension) {
            window.window?.let { window ->
                WindowCompat.setDecorFitsSystemWindows(window, false)
            }
        }
    }

    @Volatile private var stopOnFocusLoss = STOP_DICTATION_ON_FOCUS_LOSS.default
    private var changingConfiguration = false
    /** Until then (uptime) this keyboard is being replaced: a field that gets it meanwhile must not dictate. */
    private var leavingUntil = 0L
    private var dictationStartedAt = 0L

    /** Waits for a sign that a tap outside the keyboard was in the text field. */
    private var tapOutside: Job? = null
    private var hasSelection = false

    private val inputSession: ImeInputSessionLifecycle = ImeInputSessionLifecycle(
        freezeLiveText = { recognizer.freezeLiveTextForUserEdit() },
        sentField = SentField(enabled = { stopOnFocusLoss }, stop = { stopUnlessPending() })) {
        tapOutside?.cancel()
        recognizer.reset()
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) stopDictationKeepingText()
        }
    }

    /**
     * STOP_DICTATION_ON_FOCUS_LOSS: ends the current dictation, keeps the live text shown so far
     * (the composing text is committed as it stands; no final pass) and switches back to the
     * previous keyboard, as a finished dictation does, so the next field does not dictate.
     * Returns whether dictation was stopped.
     */
    private fun stopDictationKeepingText(): Boolean {
        if (!stopOnFocusLoss || changingConfiguration || !recognizer.isDictating) return false
        runCatching { recognizer.onCancel() }.onFailure {
            inputSession.cancel()
            org.futo.voiceinput.diagnostics.AppDiagnostics.event(
                org.futo.voiceinput.diagnostics.DiagnosticEvent.KEYBOARD_SWITCH_FAILED, error = it)
        }
        // Android starts the next field in the same go, before it replaces this keyboard.
        if (recognizer.switchedBack) leavingUntil = SystemClock.uptimeMillis() + LEAVING_MS
        return true
    }

    /** The app emptied the field, or a tap missed it. A result that is all still to come is not discarded. */
    private fun stopUnlessPending(): Boolean {
        if (recognizer.isFinalizing && inputSession.insertion?.holdsText != true) return false
        return stopDictationKeepingText()
    }

    /**
     * Android does not tell where the tap landed (it zeroes the position), and it may be on a word
     * to correct. In the text field a tap shows up as a click, a cursor move or a request for the
     * keyboard; without any of these it was elsewhere, and dictation stops.
     */
    private fun onTapOutside() {
        if (!stopOnFocusLoss || !recognizer.isDictating || tapOutside?.isActive == true) return
        tapOutside = lifecycle.coroutineScope.launch {
            delay(TAP_SIGN_MS)
            // With a word selected the tap may be on the app's Cut and Paste menu.
            if (BuildConfig.DEBUG) Log.d(TAP_TAG, "no sign from the field, selection=$hasSelection")
            if (!hasSelection) stopUnlessPending()
        }
    }

    /** Never log more than [sign]. */
    private fun onFieldSign(sign: String) {
        if (tapOutside?.isActive != true) return
        if (BuildConfig.DEBUG) Log.d(TAP_TAG, "in the field: $sign")
        tapOutside?.cancel()
    }

    @Deprecated("Deprecated in Java")
    override fun onViewClicked(focusChanged: Boolean) {
        @Suppress("DEPRECATION")
        super.onViewClicked(focusChanged)
        onFieldSign("click")
    }

    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean {
        onFieldSign("show")
        return super.onShowInputRequested(flags, configChange)
    }

    private fun insertionEditor() = currentInputConnection?.let { connection ->
        InputConnectionInsertionEditor(connection) { currentInputConnection === connection }
    }

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        onFieldSign("start")
        hasSelection = info.initialSelStart != info.initialSelEnd
        val key = ImeEditorKey(info.packageName, info.fieldId, info.inputType, info.imeOptions)
        // Sending a message, or another field on the same web page, may only restart input. A result
        // still to come cannot be saved here: it belongs to the old connection.
        if (restarting && inputSession.isElsewhere(key, insertionEditor(),
                settled = SystemClock.uptimeMillis() - dictationStartedAt > SETTLE_MS)) stopDictationKeepingText()
        inputSession.startInput(key, currentInputConnection, restarting)
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /** Read asynchronously per input view; commands stay off until the settings have loaded. */
    @Volatile private var commandOptions = VoiceCommandOptions()

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)

        lifecycle.coroutineScope.launch {
            val enabled = getSetting(VOICE_COMMANDS_ENABLED)
            commandOptions = VoiceCommandOptions(enabled, enabled && getSetting(VOICE_COMMANDS_DESTRUCTIVE),
                if (enabled) VoiceCommandMappings.parse(getSetting(VOICE_COMMAND_MAPPINGS)) else VoiceCommandMappings())
            stopOnFocusLoss = getSetting(STOP_DICTATION_ON_FOCUS_LOSS)
        }
        // Commands, structured-field formatting and privacy guardrails follow the field type.
        val field = FieldProfile.from(info.inputType, info.imeOptions)
        val formatting = InsertionFormatting(field, { commandOptions }, LastDictationMemory.shared,
            ImeEditorKey(info.packageName, info.fieldId, info.inputType, info.imeOptions))

        if (SystemClock.uptimeMillis() < leavingUntil) return
        val connection = currentInputConnection
        val editor = insertionEditor()
        val textClass = info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
        if (inputSession.startView(connection, editor, automaticSpacing = textClass && field.kind == FieldKind.Text, formatting)) {
            dictationStartedAt = SystemClock.uptimeMillis()
            recognizer.init()
        } else if (restarting) {
            // Some apps restart input instead of reporting a moved cursor.
            recognizer.userIsCorrecting()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // Hiding the keyboard (an app switch, the screen locking, leaving the field) would only
        // reset dictation below; with the setting on, also switch back to the previous keyboard.
        stopDictationKeepingText()
        // super would finish composition even while the same session's view is being recreated.
        inputSession.finishView(recreating = changingConfiguration)
    }

    override fun onFinishInput() {
        stopDictationKeepingText()
        inputSession.finishInput()
        super.onFinishInput()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int,
        newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        hasSelection = newSelStart != newSelEnd
        inputSession.insertion?.selectionChanged(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Reports of our own live text come while it is composing; the others are moves and edits by the user.
        if ((oldSelStart != newSelStart || oldSelEnd != newSelEnd) && inputSession.insertion?.isComposing == false) {
            onFieldSign("cursor")
            recognizer.userIsCorrecting()
        }
        recognizer.refreshSuggestions()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        changingConfiguration = true
        try {
            super.onConfigurationChanged(newConfig)
        } finally {
            changingConfiguration = false
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        inputSession.cancel()
        super.onDestroy()
        handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }

    private companion object {
        /** Bounded, in case Android keeps this service alive for the next time it is chosen. */
        const val LEAVING_MS = 2_000L
        /** Apps may still change the field this long after it got the focus. */
        const val SETTLE_MS = 3_000L
        /** Long enough for a long press that selects a word. */
        const val TAP_SIGN_MS = 1_200L
        const val TAP_TAG = "TapOutside"
    }
}
