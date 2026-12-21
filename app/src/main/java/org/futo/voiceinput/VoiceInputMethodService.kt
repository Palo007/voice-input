package org.futo.voiceinput

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.coroutineScope
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.launch
import org.futo.voiceinput.commands.FieldProfile
import org.futo.voiceinput.commands.LastDictationMemory
import org.futo.voiceinput.commands.VoiceCommandMappings
import org.futo.voiceinput.commands.VoiceCommandOptions
import org.futo.voiceinput.migration.scheduleModelMigrationJob
import org.futo.voiceinput.settings.STOP_DICTATION_ON_FOCUS_LOSS
import org.futo.voiceinput.settings.VOICE_COMMAND_MAPPINGS
import org.futo.voiceinput.settings.VOICE_COMMANDS_DESTRUCTIVE
import org.futo.voiceinput.settings.VOICE_COMMANDS_ENABLED
import org.futo.voiceinput.settings.getSetting
import org.futo.voiceinput.parakeet.startParakeetModelDownloadActivity
import org.futo.voiceinput.moonshine.startMoonshineModelDownloadActivity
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


@Preview
@Composable
fun RecognizeIMELoadingPreview() {
    RecognizerInputMethodWindow(switchBack = { }) {
        RecognizeLoadingCircle()
    }
}

@Preview
@Composable
fun PreviewRecognizeViewLoadedIME() {
    RecognizerInputMethodWindow(switchBack = { }) {
        RecognitionContent(RecognitionUiState().start("Orukeet").recording(), compact = true)
    }
}
@Preview
@Composable
fun PreviewRecognizeViewNoMicIME() {
    RecognizerInputMethodWindow(switchBack = { }) {
        RecognizeMicError(openSettings = { })
    }
}


class VoiceInputMethodService : InputMethodService(), LifecycleOwner, ViewModelStoreOwner,
    SavedStateRegistryOwner {
    private val mSavedStateRegistryController = SavedStateRegistryController.create(this)

    override val savedStateRegistry: SavedStateRegistry
        get() = mSavedStateRegistryController.savedStateRegistry

    private val mLifecycleRegistry = LifecycleRegistry(this)

    override val lifecycle
        get() = mLifecycleRegistry

    private val store = ViewModelStore()
    override val viewModelStore
        get() = store

    private fun handleLifecycleEvent(event: Lifecycle.Event) =
        mLifecycleRegistry.handleLifecycleEvent(event)

    private val inputMethodManager: InputMethodManager
        get() = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    override fun onCreate() {
        super.onCreate()
        mSavedStateRegistryController.performRestore(null)
        handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        scheduleUpdateCheckingJob(applicationContext)
        scheduleModelMigrationJob(applicationContext)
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
        override val context: Context
            get() = this@VoiceInputMethodService
        override val lifecycleScope: LifecycleCoroutineScope
            get() = this@VoiceInputMethodService.lifecycle.coroutineScope

        private val currentContent: MutableState<@Composable () -> Unit> = mutableStateOf( { } )
        override fun setContent(content: @Composable () -> Unit) {
            currentContent.value = content
            composeView?.setContent { content() }
        }

        fun refreshContent() {
            composeView?.setContent { currentContent.value() }
        }

        override fun onCancel() {
            inputSession.cancel()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToPreviousInputMethod()
            } else {
                inputMethodManager.switchToLastInputMethod(window.window!!.attributes.token)
            }
        }

        override val privateTarget: Boolean
            get() = currentInputEditorInfo?.let { FieldProfile.from(it.inputType, it.imeOptions).isPrivate } ?: false

        override fun sendResult(result: String, detectedLanguage: String?): Boolean {
            if (inputSession.insertion?.finish(result, commandLanguage ?: detectedLanguage) != true) return false
            runCatching { onCancel() }.onFailure {
                org.futo.voiceinput.diagnostics.AppDiagnostics.event(
                    org.futo.voiceinput.diagnostics.DiagnosticEvent.KEYBOARD_SWITCH_FAILED, error = it)
            }
            return true
        }

        override fun sendPartialResult(result: String): Boolean {
            return inputSession.insertion?.partial(result, commandLanguage) ?: false
        }

        override fun decodingStarted() = Unit

        override val supportsDictationEditing: Boolean = true

        override fun applyDictationEdit(edit: DictationEdit, committed: () -> Unit): Boolean =
            inputSession.insertion?.edit(edit, committed) ?: false

        override fun requestPermission() {
            // We can't ask for permission from a service
            // TODO: We could launch an activity and request it that way

            permissionResultRejected()
        }

        override fun requestParakeetModelDownload() {
            this@VoiceInputMethodService.startParakeetModelDownloadActivity()
            onCancel()
        }

        override fun requestRecognitionModelDownload(model: RecognitionModel) {
            this@VoiceInputMethodService.startRecognitionModelDownloadActivity(model)
            onCancel()
        }

        override fun requestMoonshineModelDownload() {
            this@VoiceInputMethodService.startMoonshineModelDownloadActivity()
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
        if (decorView?.findViewTreeLifecycleOwner() == null) {
            decorView?.setViewTreeLifecycleOwner(this)
        }
        if (decorView?.findViewTreeViewModelStoreOwner() == null) {
            decorView?.setViewTreeViewModelStoreOwner(this)
        }
        if (decorView?.findViewTreeSavedStateRegistryOwner() == null) {
            decorView?.setViewTreeSavedStateRegistryOwner(this)
        }

        window.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // A tap outside the keyboard (an app's Send button, the field, another app) arrives as
        // ACTION_OUTSIDE on the decor view; the tap itself still goes to the app underneath.
        window.window?.addFlags(WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        decorView?.setOnTouchListener { _, event ->
            if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return@setOnTouchListener false
            // After recording has stopped, a tap must not discard a result that is all still to come.
            // With text already in the field it is stopped, as the tap may move the cursor.
            if (!recognizer.isFinalizing || inputSession.insertion?.holdsText == true) stopDictationKeepingText()
            // Consumed, so the dialog never treats it as a cancelling outside touch.
            true
        }
    }

    private var composeView: ComposeView? = null

    override fun onCreateInputView(): View {
        // The input view is the main view where the user inputs text via keyclicks, handwriting,
        // gestures, or in this case there is a voice input menu.
        composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setParentCompositionContext(null)

            this@VoiceInputMethodService.setOwners()
        }

        updateNavigationBarVisibility()
        return composeView!!
    }

    override fun onCreateCandidatesView(): View? {
        // The candidates view shows potential word corrections or suggestions for the user to select.
        // Return null, as the voice input does not need this.
        return null
    }

    private fun updateNavigationBarVisibility() {
        if(SupportsNavbarExtension) {
            window.window?.let { window ->
                WindowCompat.setDecorFitsSystemWindows(window, false)
            }
        }
    }

    private val inputSession: ImeInputSessionLifecycle = ImeInputSessionLifecycle(
        freezeLiveText = { recognizer.freezeLiveTextForUserEdit() }) { recognizer.reset() }
    private var changingConfiguration = false

    @Volatile private var stopOnFocusLoss = STOP_DICTATION_ON_FOCUS_LOSS.default

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) stopDictationKeepingText()
        }
    }

    /**
     * STOP_DICTATION_ON_FOCUS_LOSS: ends the current dictation, keeps the live text shown so far
     * (the composing text is committed as it stands; no final pass) and switches back to the
     * previous keyboard, as a finished dictation does, so the next field does not dictate.
     * On a tap outside the keyboard this runs on the touch down, before the app handles the tap.
     */
    private fun stopDictationKeepingText() {
        if (!stopOnFocusLoss || changingConfiguration || !recognizer.isDictating) return
        runCatching { recognizer.onCancel() }.onFailure {
            inputSession.cancel()
            org.futo.voiceinput.diagnostics.AppDiagnostics.event(
                org.futo.voiceinput.diagnostics.DiagnosticEvent.KEYBOARD_SWITCH_FAILED, error = it)
        }
    }

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        inputSession.startInput(ImeEditorKey(info.packageName, info.fieldId, info.inputType, info.imeOptions),
            currentInputConnection, restarting)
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

        val connection = currentInputConnection
        val editor = connection?.let { InputConnectionInsertionEditor(it) { currentInputConnection === it } }
        val textClass = info.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val prose = variation in setOf(InputType.TYPE_TEXT_VARIATION_NORMAL,
            InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)
        if (inputSession.startView(connection, editor, automaticSpacing = textClass && prose, formatting)) {
            recognizer.reset()
            recognizer.init()
        } else {
            recognizer.refreshContent()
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
        inputSession.insertion?.selectionChanged(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        changingConfiguration = true
        try {
            super.onConfigurationChanged(newConfig)
        } finally {
            changingConfiguration = false
        }
        updateNavigationBarVisibility()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOffReceiver) }
        inputSession.cancel()
        super.onDestroy()
        handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}
