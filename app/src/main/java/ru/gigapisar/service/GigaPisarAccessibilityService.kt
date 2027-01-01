package ru.gigapisar.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.InputMethod
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.gigapisar.MainActivity
import ru.gigapisar.R
import ru.gigapisar.audio.AudioRecorder
import ru.gigapisar.brain.Brain
import ru.gigapisar.brain.BrainException
import ru.gigapisar.brain.BrainProvider
import ru.gigapisar.brain.BrainProviders
import ru.gigapisar.brain.KeyVault
import ru.gigapisar.brain.brainRussian
import ru.gigapisar.insertion.SendButton
import ru.gigapisar.insertion.InputTypes
import ru.gigapisar.insertion.LiveTyping
import ru.gigapisar.insertion.TextInserter
import ru.gigapisar.model.ModelDownload
import ru.gigapisar.model.ModelManager
import ru.gigapisar.overlay.FabPreview
import ru.gigapisar.overlay.OverlayManager
import ru.gigapisar.overlay.RecordingPill
import ru.gigapisar.overlay.TakeChoicesView
import ru.gigapisar.settings.AppLanguage
import ru.gigapisar.settings.InsertionMode
import ru.gigapisar.settings.TakeEdit
import ru.gigapisar.settings.UpperKey
import ru.gigapisar.settings.SettingsRepository
import ru.gigapisar.share.SharedSpeech
import ru.gigapisar.overlay.LiveCaption
import ru.gigapisar.speech.GigaAmOnnxRecognizer
import ru.gigapisar.speech.TinyAsr
import ru.gigapisar.text.Dashes
import ru.gigapisar.text.Hesitations
import ru.gigapisar.text.SimpleSyntax
import ru.gigapisar.update.Updates

class GigaPisarAccessibilityService : AccessibilityService() {
    private val serviceScope =
        CoroutineScope(
            SupervisorJob() +
                Dispatchers.Main.immediate,
        )

    private val audioRecorder =
        AudioRecorder(
            onTimeout = {
                handleRecordingStop()
            },
        )

    private val audioManager: AudioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    private lateinit var modelManager:
        ModelManager

    private lateinit var recognizer:
        GigaAmOnnxRecognizer

    private lateinit var inserter:
        TextInserter

    private lateinit var overlay:
        OverlayManager

    private lateinit var pill:
        RecordingPill

    /** Checked at most every few seconds: validating the model reads its files. */
    private var modelReady = false
    private var modelCheckedAt = 0L

    private var insertionMode =
        InsertionMode.TEXT_FIELD

    private var virtualButtonEnabled = true
    private var volumeKeyEnabled = true
    private var sendKeyEnabled = false
    private var vibrationEnabled = true
    private var fabGestures = true
    private var noClipboard = false
    private var simpleSyntax = false
    private var dropHesitations = true
    private var noFinalPeriod = false

    /** TinyASR is chosen and downloaded; [liveTake] is the recording it is hearing now. */
    private var tinyOn = false
    private val tinyHolder = lazy { TinyAsr(this) }
    private val tiny by tinyHolder
    private var liveTake: TinyAsr.Take? = null
    private val caption by lazy { LiveCaption(this) }
    private val typingWorker = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "LiveTyping") }
    private var liveTyping: LiveTyping? = null
    private var heardSettled = ""
    private var heardTentative = ""
    private var fabHiddenApps: Set<String> = emptySet()
    private var fabScale = 1f
    private var fabOpacity = SettingsRepository.FAB_OPACITY_DEFAULT
    private var fabPreviewing = false

    @Volatile
    private var brainSettings = SettingsRepository.BrainSettings()

    private var focusedNode:
        AccessibilityNodeInfo? = null

    private var recordingJob: Job? = null

    /** The volume key whose press is being followed; 0 when none is. */
    private var heldKey = 0

    /** Whether holding [heldKey] starts a recording, and what a short press of it does. */
    private var heldKeyRecords = false
    private var heldKeyTap = Tap.VOLUME
    private var volumeKeyHoldTriggered = false
    private var volumeKeyStartedRecording = false

    /** A double press of volume down started a recording that goes on without holding the key. */
    private var volumeKeyHandsFree = false

    /** The key whose release must not become a volume step (the second press of a double press); 0 when none. */
    private var swallowedKey = 0

    /** A short press that waits to see whether a second one follows. */
    private var volumeKeyPendingTap: Runnable? = null

    /** A short press sends only for a short while after a dictation went into a field of this app. */
    private var sendArmedUntil = 0L

    /** The last dictation that went into a field, and until when volume up may hand it to the Brain. */
    private var lastTake: Take? = null

    /** The take before the recording under way, and its app: the new one may continue it. */
    private var takeBefore: Take? = null
    private var takeBeforePackage: String? = null
    private var brainArmedUntil = 0L
    private var takePackage: String? = null
    private var brainJob: Job? = null

    /** The buttons after a dictation by the floating button (send, tidy, shorten, translate). */
    private var takeChoices = SettingsRepository.TakeChoices()

    /** What the sample column in the settings shows while its size is picked. */
    private var sampleChoices: List<TakeChoicesView.Choice> = emptyList()

    /** The recording under way was started by a tap on the floating button. */
    private var takeFromFab = false

    @Volatile
    private var recording = false

    private val mainHandler =
        Handler(Looper.getMainLooper())

    private val volumeKeyHoldRunnable =
        Runnable {
            if (heldKey == 0) {
                return@Runnable
            }

            volumeKeyHoldTriggered = true

            if (!recording && recordingJob?.isActive != true) {
                handleRecordingStart()
                volumeKeyStartedRecording = recording
            }
        }

    override fun onServiceConnected() {
        super.onServiceConnected()

        // Shared with the speech Pisar lends to our other apps: one loaded model in the process.
        modelManager = SharedSpeech.manager(this)
        recognizer = SharedSpeech.recognizer(this)
        SharedSpeech.keepForService(true)

        inserter =
            TextInserter(this)

        pill =
            RecordingPill(this)

        // A minute after start: the phone has settled and has network by then.
        mainHandler.postDelayed(updateCheck, 60_000)

        overlay =
            OverlayManager(
                this,
                onRecordingStart = {
                    handleRecordingStart(fromButton = true, fromFab = true)
                },
                onRecordingStop = {
                    handleRecordingStop()
                },
                onRecordingCancel = {
                    handleRecordingCancel()
                },
                onLocked = {
                    buzz()
                },
            )

        serviceScope.launch {
            SettingsRepository
                .insertionMode(this@GigaPisarAccessibilityService)
                .collectLatest { mode ->

                    insertionMode = mode

                    if (mode == InsertionMode.TEXT_FIELD) {
                        updateFocusedNode()
                    } else {
                        updateButtonVisibility()
                    }
                }
        }

        serviceScope.launch {
            SettingsRepository
                .fabHiddenApps(this@GigaPisarAccessibilityService)
                .collectLatest { apps ->
                    fabHiddenApps = apps
                    updateButtonVisibility()
                }
        }

        serviceScope.launch {
            SettingsRepository
                .fabScale(this@GigaPisarAccessibilityService)
                .collectLatest { scale ->
                    fabScale = scale
                    if (FabPreview.scale.value == null) overlay.setScale(scale)
                }
        }

        serviceScope.launch {
            SettingsRepository
                .fabOpacity(this@GigaPisarAccessibilityService)
                .collectLatest { opacity ->
                    fabOpacity = opacity
                    if (FabPreview.opacity.value == null) overlay.setGlassOpacity(opacity)
                }
        }

        serviceScope.launch {
            // The glass slider moves: the button shows with that glass, then back to the saved one.
            FabPreview.opacity.collectLatest { opacity ->
                overlay.setGlassOpacity(opacity ?: fabOpacity)
            }
        }

        serviceScope.launch {
            // While the size slider moves, the real button shows at that size; a moment after it
            // stops, back to the saved size and the usual rules.
            // On the button's settings page it stays out the whole time.
            kotlinx.coroutines.flow.combine(FabPreview.scale, FabPreview.onPage) { scale, page -> scale to page }
                .collectLatest { (scale, page) ->
                if (scale != null || page) {
                    fabPreviewing = true
                    overlay.setScale(scale ?: fabScale)
                    updateButtonVisibility()
                    overlay.previewing = true
                } else if (fabPreviewing) {
                    delay(FAB_PREVIEW_LINGER_MS)
                    fabPreviewing = false
                    overlay.previewing = false
                    overlay.setScale(fabScale)
                    updateButtonVisibility()
                }
            }
        }

        serviceScope.launch {
            SettingsRepository
                .virtualButtonVisible(this@GigaPisarAccessibilityService)
                .collectLatest { visible ->
                    virtualButtonEnabled = visible
                    updateButtonVisibility()
                }
        }

        serviceScope.launch {
            SettingsRepository
                .volumeKeyEnabled(this@GigaPisarAccessibilityService)
                .collectLatest { enabled -> volumeKeyEnabled = enabled }
        }

        serviceScope.launch {
            SettingsRepository.decideSendKey(this@GigaPisarAccessibilityService)
            SettingsRepository
                .sendKey(this@GigaPisarAccessibilityService)
                .collectLatest { enabled -> sendKeyEnabled = enabled }
        }

        serviceScope.launch {
            SettingsRepository
                .takeChoices(this@GigaPisarAccessibilityService)
                .collectLatest { choices ->
                    takeChoices = choices
                    if (!choicesFold()) mainHandler.removeCallbacks(hideChoicesRunnable)
                    if (FabPreview.choicesScale.value == null) overlay.choicesScale = choices.scale
                    if (overlay.choicesInStrip != choicesInStrip()) hideTakeChoices()
                    overlay.choicesInStrip = choicesInStrip()
                    overlay.stripField = ::fieldBounds
                    overlay.stripSelection = { lastTake?.selection == true }
                    if (!choices.enabled) hideTakeChoices()
                }
        }

        serviceScope.launch {
            // While the slider of their size moves, a sample of the buttons shows by the floating one.
            FabPreview.choicesScale.collectLatest { scale ->
                if (scale != null) {
                    overlay.choicesScale = scale
                    if (recording) return@collectLatest
                    if (overlay.choicesShown && overlay.choicesSample) {
                        overlay.updateChoices(sampleChoices)
                    } else {
                        hideTakeChoices()
                        sampleChoices = takeChoiceList(null, sample = true)
                        overlay.choicesInStrip = choicesInStrip()
                        overlay.showChoices(sampleChoices, onPick = {}, onOutside = {}, sample = true)
                    }
                } else if (overlay.choicesSample) {
                    delay(FAB_PREVIEW_LINGER_MS)
                    if (overlay.choicesSample) overlay.hideChoices()
                }
            }
        }

        serviceScope.launch {
            SettingsRepository
                .noClipboard(this@GigaPisarAccessibilityService)
                .collectLatest { enabled -> noClipboard = enabled }
        }
        serviceScope.launch {
            SettingsRepository
                .simpleSyntax(this@GigaPisarAccessibilityService)
                .collectLatest { enabled -> simpleSyntax = enabled }
        }
        serviceScope.launch {
            SettingsRepository
                .dropHesitations(this@GigaPisarAccessibilityService)
                .collectLatest { enabled -> dropHesitations = enabled }
        }
        serviceScope.launch {
            SettingsRepository
                .noFinalPeriod(this@GigaPisarAccessibilityService)
                .collectLatest { enabled -> noFinalPeriod = enabled }
        }
        serviceScope.launch {
            // The download's end matters too: the choice alone does not make the model usable.
            SettingsRepository
                .tinyAsr(this@GigaPisarAccessibilityService)
                .combine(ModelDownload.tinyState) { picked, _ -> picked && modelManager.isTinyInstalled() }
                .collectLatest { enabled ->
                    if (enabled == tinyOn) return@collectLatest
                    tinyOn = enabled
                    SharedSpeech.keepForService(!enabled)
                    // One model in memory at a time. A guest app's take loads GigaAM again by itself.
                    if (enabled) {
                        tiny.prepare()
                        withContext(Dispatchers.IO) { recognizer.close() }
                    } else {
                        tiny.close()
                    }
                }
        }

        serviceScope.launch {
            SettingsRepository
                .vibrationEnabled(this@GigaPisarAccessibilityService)
                .collectLatest { enabled -> vibrationEnabled = enabled }
        }

        serviceScope.launch {
            SettingsRepository
                .fabGestures(this@GigaPisarAccessibilityService)
                .collectLatest { enabled ->
                    fabGestures = enabled
                    overlay.gestures = enabled
                }
        }

        serviceScope.launch {
            SettingsRepository
                .brain(this@GigaPisarAccessibilityService)
                .collectLatest { settings -> brainSettings = settings }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key != KeyEvent.KEYCODE_VOLUME_DOWN && key != KeyEvent.KEYCODE_VOLUME_UP) {
            return false
        }
        val pressed = event.action == KeyEvent.ACTION_DOWN
        val released = event.action == KeyEvent.ACTION_UP

        // The release of a press that began a hands-free recording or ended one: swallowed, so
        // that the system does not turn it into a volume step of its own.
        if (swallowedKey == key) {
            if (released) swallowedKey = 0
            return true
        }

        // A hands-free recording (a double press started it) ends on the next single press, no
        // matter which app or field is in front by then.
        if (volumeKeyHandsFree && recordsWith(key)) {
            if (pressed && event.repeatCount == 0) {
                swallowedKey = key
                handleRecordingStop()
            }
            return true
        }

        if (heldKey != 0) {
            // The other key during a press stays what it is in the system.
            if (key != heldKey) return false
            if (released) finishKeyPress(event)
            return true
        }

        if (!pressed || event.repeatCount != 0) {
            return false
        }
        // No text field open (or only the lock screen's PIN): ordinary volume keys.
        if (!volumeKeyAllowed()) {
            return false
        }
        if (inSiblingApp()) {
            return false
        }
        // The phone itself sounds, through its speaker or the earpiece: the keys are the
        // system's. Nobody dictates over that, and the system knows which volume is heard.
        // With a car, a speaker or headphones connected nothing changes: people dictate in a
        // car with its audio on, and a connected car can look like playback even in silence.
        if (!externalOutputConnected() && soundIsPlaying()) {
            return false
        }

        // Recording by key may be off in settings: then a key is taken only for its short press.
        val records = volumeKeyEnabled && recordsWith(key)
        val tap = tapAction(key)
        // Volume up that edits never records, and a hold of it does nothing at all: a finger
        // that missed volume down does not run the sound up to the top.
        val guarded =
            volumeKeyEnabled &&
                key == KeyEvent.KEYCODE_VOLUME_UP &&
                upperSwaps() &&
                insertionMode == InsertionMode.TEXT_FIELD
        if (!records && !guarded && tap == Tap.VOLUME) {
            return false
        }

        if (records && key == KeyEvent.KEYCODE_VOLUME_DOWN && volumeKeyPendingTap != null) {
            // The second press of a double press: record without holding instead of
            // lowering the volume a second time.
            cancelPendingVolumeTap()
            swallowedKey = key
            startVolumeHandsFree()
            return true
        }

        heldKey = key
        heldKeyRecords = records
        heldKeyTap = tap
        volumeKeyHoldTriggered = false
        volumeKeyStartedRecording = false
        if (records) {
            mainHandler.postDelayed(volumeKeyHoldRunnable, VOLUME_RECORDING_HOLD_DELAY_MS)
        }
        return true
    }

    /** The key that was being followed is let go: a hold ends its recording, a short press acts. */
    private fun finishKeyPress(event: KeyEvent) {
        val key = heldKey
        val records = heldKeyRecords
        val tap = heldKeyTap
        mainHandler.removeCallbacks(volumeKeyHoldRunnable)
        heldKey = 0

        when {
            volumeKeyHoldTriggered -> if (volumeKeyStartedRecording) handleRecordingStop()
            // A key that does not record was held, not tapped: nothing happens.
            !records && event.eventTime - event.downTime >= VOLUME_RECORDING_HOLD_DELAY_MS -> Unit
            // A short press of volume down may be the first half of a double press, so it waits
            // for the window: otherwise a hands-free recording would begin with the sound
            // already lowered, or with the message already sent.
            records && key == KeyEvent.KEYCODE_VOLUME_DOWN -> schedulePendingVolumeTap(key, tap)
            else -> performTap(key, tap)
        }

        volumeKeyHoldTriggered = false
        volumeKeyStartedRecording = false
    }

    /** What a short press of a volume key means. */
    private enum class Tap { VOLUME, SEND, BRAIN }

    /** Volume up is set to swap the text after a dictation, not to record and not left to the system. */
    private fun upperSwaps(): Boolean = brainSettings.upper != UpperKey.RECORD && brainSettings.upper != UpperKey.VOLUME

    /** Holding volume down records; volume up does too when set to, in a text field. */
    private fun recordsWith(key: Int): Boolean =
        when (key) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> brainSettings.lowerOn
            KeyEvent.KEYCODE_VOLUME_UP -> brainSettings.upper == UpperKey.RECORD && insertionMode == InsertionMode.TEXT_FIELD
            else -> false
        }

    private fun tapAction(key: Int): Tap =
        when {
            key == KeyEvent.KEYCODE_VOLUME_UP && brainSettings.upper == UpperKey.VOLUME -> Tap.VOLUME
            // Switched off on its page: volume down is a plain volume key, sending included.
            key == KeyEvent.KEYCODE_VOLUME_DOWN && !brainSettings.lowerOn -> Tap.VOLUME
            key == KeyEvent.KEYCODE_VOLUME_UP && upperSwaps() ->
                if (brainKeyArmed()) Tap.BRAIN else Tap.VOLUME
            sendKeyArmed() -> Tap.SEND
            else -> Tap.VOLUME
        }

    private fun performTap(
        key: Int,
        tap: Tap,
    ) {
        when (tap) {
            Tap.VOLUME -> stepVolume(key)
            Tap.SEND -> sendWithKey(key)
            Tap.BRAIN -> brainKeyPressed()
        }
    }

    /** A short press of volume down acts only if no second press arrives first and makes it a double. */
    private fun schedulePendingVolumeTap(
        key: Int,
        tap: Tap,
    ) {
        cancelPendingVolumeTap()

        val runnable =
            Runnable {
                volumeKeyPendingTap = null
                performTap(key, tap)
            }

        volumeKeyPendingTap = runnable
        mainHandler.postDelayed(runnable, VOLUME_DOUBLE_TAP_WINDOW_MS)
    }

    private fun cancelPendingVolumeTap() {
        volumeKeyPendingTap?.let { mainHandler.removeCallbacks(it) }
        volumeKeyPendingTap = null
    }

    /** One volume step, the way the key itself would have made it. */
    private fun stepVolume(key: Int) {
        // The stream is named outright: some firmwares (Vivo) ignore "let Android pick" from a service.
        // A messenger may play a voice message the way a call sounds without entering a call
        // mode, so the mode alone does not tell which volume is heard.
        val voice = inCall() || activeUsages().contains(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        audioManager.adjustStreamVolume(
            if (voice) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC,
            if (key == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI,
        )
    }

    private fun inCall(): Boolean =
        audioManager.mode == AudioManager.MODE_IN_CALL ||
            audioManager.mode == AudioManager.MODE_IN_COMMUNICATION

    /** What is being played right now, as the usages of the active players. */
    private fun activeUsages(): List<Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                audioManager.activePlaybackConfigurations.map { it.audioAttributes.usage }
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }

    /**
     * A call is on or something is playing. With a screen reader on only players that name what
     * they play count: Jieshuo keeps a player of its own going all the while the screen is on,
     * without saying what it plays, and Android counts such a player as music — so the keys
     * would never record at all. Their speech normally goes out as accessibility sound, which
     * does not count either.
     */
    private fun soundIsPlaying(): Boolean {
        if (inCall()) return true
        val usages = activeUsages()
        return if (screenReaderOn()) {
            usages.any { it in NAMED_PLAYBACK_USAGES }
        } else {
            audioManager.isMusicActive || usages.any { it in PLAYBACK_USAGES }
        }
    }

    /** TalkBack, Jieshuo or another screen reader is on. */
    private fun screenReaderOn(): Boolean =
        try {
            val manager = getSystemService(AccessibilityManager::class.java)
            manager != null &&
                (
                    manager.isTouchExplorationEnabled ||
                        manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN).isNotEmpty()
                )
        } catch (_: Exception) {
            false
        }

    /**
     * A car, a speaker or headphones are connected, by Bluetooth or by wire. Android does not
     * tell a car from headphones without the Bluetooth permission, so they are all one case.
     */
    private fun externalOutputConnected(): Boolean =
        try {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in EXTERNAL_OUTPUT_TYPES }
        } catch (_: Exception) {
            false
        }

    /**
     * A double press of volume down: the recording goes on without holding the key, and the next
     * single press ends it and inserts the text. The button says "Вставить" until then, so a tap
     * on it ends the recording too.
     */
    private fun startVolumeHandsFree() {
        if (recording) {
            // The hold timer started a recording a moment ago: keep it and make it hands-free.
            volumeKeyHandsFree = true
            overlay.lockHandsFree()
            updateButtonVisibility()
            return
        }

        handleRecordingStart(fromButton = true)

        if (!recording) {
            // No microphone permission or no model: nothing to end with the next press.
            return
        }

        volumeKeyHandsFree = true
        overlay.lockHandsFree()
        updateButtonVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return

        // The undo offer goes away once the user types or leaves; not on our own insertion.
        // The "Copy" offer stays until its time is up or the user leaves the app, not on typing;
        // events from Pisar's own windows (the pill itself) never count.
        if (pill.showsAction &&
            event.packageName?.toString() != packageName &&
            SystemClock.uptimeMillis() - undoShownAt > 800 &&
            (
                (pillOffersUndo && event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) ||
                    event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            )
        ) {
            pill.hide()
        }

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            dropChoicesOfSentTake()
            dropStripOnTyping(event)
        }
        if (overlay.stripBounds != null) {
            // The field moves with the keyboard and grows with its text: looked at now and once it has settled.
            mainHandler.removeCallbacks(followFieldRunnable)
            mainHandler.postDelayed(followFieldRunnable, STRIP_FOLLOW_MS)
            mainHandler.postDelayed(followFieldRunnable, STRIP_SETTLE_MS)
        }
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED && insertionMode == InsertionMode.TEXT_FIELD) {
            // The handles are still being dragged: look once the selection has settled.
            mainHandler.removeCallbacks(selectionRunnable)
            mainHandler.postDelayed(selectionRunnable, SELECTION_SETTLE_MS)
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            -> {
                if (insertionMode == InsertionMode.TEXT_FIELD) {
                    updateFocusedNode(event)
                }
            }
        }
    }

    private fun updateFocusedNode(event: AccessibilityEvent? = null) {
        val node = findFocusedEditable(event)

        if (focusedNode != node) {
            recycleNode(focusedNode)
            focusedNode = node
        }
        updateButtonVisibility()
    }

    /**
     * Android Auto keeps the keyguard "locked" under the apps the driver opens on the phone,
     * so a locked keyguard alone no longer blocks the key: only the lock screen's own fields
     * (PIN, reply from a notification) do, and so does no field at all.
     */
    private fun volumeKeyAllowed(): Boolean {
        val editable = findFocusedEditable()
        val locked = onLockScreen()
        val lockScreenField = editable?.packageName == "com.android.systemui"
        return when {
            locked && (editable == null || lockScreenField) -> false
            insertionMode == InsertionMode.TEXT_FIELD && editable == null -> false
            else -> true
        }
    }

    /** The PIN or password field of the lock screen is a text field too, but not one for dictation. */
    private fun onLockScreen(): Boolean = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun updateButtonVisibility() {
        val shouldShow =
            fabPreviewing && virtualButtonEnabled ||
                // A hands-free recording is ended only with the button: it stays until then —
                // but only if the button was on in the first place, not instead of the pill.
                recording &&
                overlay.handsFree &&
                virtualButtonEnabled ||
                virtualButtonEnabled &&
                (
                    insertionMode == InsertionMode.CLIPBOARD ||
                        focusedNode != null
                ) &&
                !hiddenInCurrentApp() &&
                !onLockScreen()

        overlay.setButtonVisible(shouldShow)
        // The choices belong to the take in this field: gone with the button, or in another app.
        // The sample from the settings belongs to no take.
        if (overlay.choicesShown && !overlay.choicesSample) {
            val front = if (shouldShow) activePackage() else null
            if (!shouldShow || (front != null && front != takePackage)) hideTakeChoices()
        }

        val now = SystemClock.elapsedRealtime()
        if (now - modelCheckedAt > 3000) {
            modelCheckedAt = now
            modelReady = modelManager.isInstalled()
        }
        overlay.setAvailable(modelReady)
    }

    /** The app on screen is one where the user chose to hide the floating button. */
    private fun hiddenInCurrentApp(): Boolean {
        if (inSiblingApp()) return true
        if (fabHiddenApps.isEmpty()) return false
        val pkg = currentPackage()
        return pkg != null && pkg in fabHiddenApps
    }

    private fun currentPackage(): String? =
        focusedNode?.packageName?.toString()
            ?: try {
                rootInActiveWindow?.packageName?.toString()
            } catch (_: Exception) {
                null
            }

    /**
     * Valet, our assistant, is in front: it listens with its own microphone button (and asks
     * Pisar for the text), so Pisar shows no button over its field and leaves the volume keys
     * alone. Two recorders must never fight for one microphone.
     */
    private fun inSiblingApp(): Boolean = currentPackage() in SIBLING_APPS

    private fun findFocusedEditable(event: AccessibilityEvent? = null): AccessibilityNodeInfo? {
        val eventSource = event?.source
        if (eventSource != null && eventSource.isEditable && eventSource.isEnabled && eventSource.isFocused) {
            return if (forDictation(eventSource)) eventSource else null
        }

        return try {
            val focused =
                findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

            when {
                focused == null || !focused.isEnabled -> null
                focused.isEditable -> focused.takeIf { forDictation(it) }
                // Samsung Notes draws its own editor: the system sees no field, only the
                // keyboard channel the editor keeps open. That channel says where to type.
                keyboardEditorOpen(focused) -> focused
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * A number pad, a phone number, a date or the dialer's digits are fields, but not ones
     * anyone dictates into: no button there, and the volume key stays plain volume.
     */
    private fun forDictation(node: AccessibilityNodeInfo): Boolean {
        val type =
            try {
                node.inputType
            } catch (_: Exception) {
                0
            }
        val pkg = node.packageName?.toString()
        return forDictation(type, pkg)
    }

    private fun forDictation(
        type: Int,
        pkg: String?,
    ): Boolean {
        when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> return false
        }
        pkg ?: return true
        return !pkg.contains("dialer", ignoreCase = true) && !pkg.endsWith(".phone") && !pkg.contains("incallui")
    }

    /**
     * Android 13+: whether the app that holds [focused] has a text editor connected to the
     * keyboard right now. A connected editor with a text input type is a place to dictate even
     * when the view that has the focus is not a text field to the system.
     */
    private fun keyboardEditorOpen(focused: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            val method = inputMethod ?: return false
            val editor = method.currentInputEditorInfo ?: return false
            method.currentInputConnection != null &&
                editor.packageName == focused.packageName?.toString() &&
                editor.inputType != InputType.TYPE_NULL &&
                forDictation(editor.inputType, editor.packageName)
        } catch (_: Throwable) {
            false
        }
    }

    /** The keyboard channel opening or closing is a focus change the events above do not report. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onCreateInputMethod(): InputMethod =
        // The input method can start before the service is connected, with no overlay yet.
        object : InputMethod(this) {
            override fun onStartInput(
                attribute: android.view.inputmethod.EditorInfo,
                restarting: Boolean,
            ) {
                super.onStartInput(attribute, restarting)
                if (insertionMode == InsertionMode.TEXT_FIELD) mainHandler.post { if (::overlay.isInitialized) updateFocusedNode() }
            }

            override fun onFinishInput() {
                super.onFinishInput()
                if (insertionMode == InsertionMode.TEXT_FIELD) mainHandler.post { if (::overlay.isInitialized) updateFocusedNode() }
            }
        }

    @Suppress("DEPRECATION")
    private fun recycleNode(node: AccessibilityNodeInfo?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            try {
                node?.recycle()
            } catch (_: Throwable) {
                // Ignore already recycled
            }
        }
    }

    private fun handleRecordingStart(
        fromButton: Boolean = false,
        fromFab: Boolean = false,
    ) {
        if (recording) {
            return
        }
        // A new dictation: the buttons of the last one are about a text that is done with.
        hideTakeChoices()

        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notifyUser(
                ui().getString(
                    R.string.microphone_required,
                ),
            )

            overlay.setIdle()
            return
        }

        if (!tinyOn && !modelManager.isInstalled()) {
            notifyUser(
                ui().getString(
                    R.string.model_required,
                ),
            )

            overlay.setIdle()
            openAppForSetup()
            return
        }

        listenLive()
        if (!audioRecorder.start()) {
            dropLive()
            notifyUser(
                ui().getString(
                    R.string.audio_record_error,
                ),
            )

            overlay.setIdle()
            return
        }

        recording = true
        takeFromFab = fromFab
        watchForLeaving()
        overlay.setLevelSource { audioRecorder.level }
        if (fromButton && fabGestures && overlay.canShowStrip) {
            // The strip next to the button shows the time and the way to cancel.
            overlay.setRecording()
        } else if (fromFab) {
            // The rings around the button show the voice: no wave by the field on top of them.
            overlay.setRecording(withHints = false)
        } else {
            overlay.setRecording(withHints = false)
            pill.showListening(focusedFieldBounds()) { audioRecorder.level }
        }
        buzz()
    }

    /** TinyASR hears the recording as it goes; its words show in the field, or above one that cannot be typed into live. */
    private fun listenLive() {
        dropLive()
        if (!tinyOn) return
        var mine: TinyAsr.Take? = null
        val take =
            tiny.begin { settled, tentative ->
                mainHandler.post {
                    // A password is never shown on the screen.
                    if (recording && liveTake === mine && focusedNode?.isPassword != true) {
                        showLive(settled, tentative)
                    }
                }
            }
        mine = take
        liveTake = take
        liveTyping = typeLive()
        audioRecorder.onAudio = take::feed
    }

    private fun showLive(
        settled: String,
        tentative: String,
    ) {
        heardSettled = settled
        heardTentative = tentative
        val typing = liveTyping
        if (typing != null && !typing.lost) {
            typing.show(settled, tentative)
            if (!takeFromFab) focusedFieldBounds()?.let(pill::keepAbove)
        } else {
            caption.show(settled, tentative, focusedFieldBounds(), pillShown = !takeFromFab)
        }
    }

    /** Types the words of the take that begins into the field itself, where Android and the field allow it. */
    private fun typeLive(): LiveTyping? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || insertionMode != InsertionMode.TEXT_FIELD) return null
        if (focusedNode?.isPassword == true) return null
        var mine: LiveTyping? = null
        mine =
            LiveTyping(typingWorker, {
                inputMethod
                    ?.takeUnless { InputTypes.isPassword(it.currentInputEditorInfo?.inputType ?: 0) }
                    ?.currentInputConnection
            }) {
                // The words go on above the field.
                mainHandler.post { if (recording && liveTyping === mine) showLive(heardSettled, heardTentative) }
            }
        return mine
    }

    private fun dropLive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) liveTyping?.withdraw()
        liveTyping = null
        audioRecorder.onAudio = null
        liveTake?.cancel()
        liveTake = null
        caption.hide()
    }

    /** The app and the lock the recording began with, and how many checks in a row found it left. */
    private var recordingPackage: String? = null
    private var recordingLocked = false
    private var recordingScreenOn = true
    private var leftChecks = 0

    /**
     * A hands-free recording, often one begun by accident, must not go on after the person has
     * left the app: there is no field for the text any more. Looked at on a timer, as leaving
     * brings no event to rely on; twice in a row, so a window passing by does not count.
     */
    private val leavingCheck =
        object : Runnable {
            override fun run() {
                if (!recording) return
                leftChecks = if (overlay.handsFree && leftRecordingApp()) leftChecks + 1 else 0
                if (leftChecks >= 2) {
                    handleRecordingCancel()
                    updateFocusedNode()
                    notifyUser(ui().getString(R.string.take_canceled))
                    return
                }
                mainHandler.postDelayed(this, LEAVING_CHECK_MS)
            }
        }

    private fun watchForLeaving() {
        mainHandler.removeCallbacks(leavingCheck)
        // With the text going to the clipboard no app is needed: it may be dictated on the move.
        if (insertionMode != InsertionMode.TEXT_FIELD) return
        recordingPackage = frontApp()
        recordingLocked = onLockScreen()
        recordingScreenOn = screenOn()
        leftChecks = 0
        mainHandler.postDelayed(leavingCheck, LEAVING_CHECK_MS)
    }

    private fun leftRecordingApp(): Boolean {
        // The screen stays on while recording: one switched off or locked is the person's own doing.
        if (recordingScreenOn && !screenOn()) return true
        // Android Auto keeps the phone "locked" under its apps: locked from the start is no sign
        // of leaving.
        if (onLockScreen() && !recordingLocked) return true
        val front = frontApp() ?: return false
        val from = recordingPackage
        if (from == null) recordingPackage = front
        return from != null && front != from
    }

    private fun screenOn(): Boolean = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false

    /** The app in front; null when that is unknown or it is the notification shade or the keyboard. */
    private fun frontApp(): String? =
        try {
            rootInActiveWindow
                ?.takeIf { it.window?.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                ?.packageName
                ?.toString()
        } catch (_: Exception) {
            null
        }

    /** A slide toward "cancel" or a tap on it: the recording is thrown away, nothing is inserted. */
    private fun handleRecordingCancel() {
        if (!recording) {
            overlay.setIdle()
            return
        }
        recording = false
        volumeKeyHandsFree = false
        audioRecorder.cancel()
        dropLive()
        overlay.setIdle()
        pill.hide()
        buzz()
        updateButtonVisibility()
    }

    private fun handleRecordingStop() {
        if (!recording) {
            overlay.setIdle()
            return
        }

        recording = false
        volumeKeyHandsFree = false
        takeBefore = lastTake
        takeBeforePackage = takePackage
        lastTake = null

        overlay.setProcessing()
        // The floating button shows the work itself; the pill is for the volume keys.
        if (takeFromFab) pill.hide() else pill.showProcessing()
        buzz()

        val live = liveTake
        liveTake = null
        val typing = liveTyping
        liveTyping = null
        caption.hide()
        recordingJob?.cancel()

        recordingJob =
            serviceScope.launch(
                Dispatchers.IO,
            ) {
                try {
                    val audio =
                        audioRecorder.stop()

                    if (
                        audio.size <
                        AudioRecorder.SAMPLE_RATE / 5
                    ) {
                        live?.cancel()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) typing?.withdraw()
                        // A quick tap is not a mistake worth a message: just go back to idle.
                        withContext(Dispatchers.Main) {
                            keepTakeBefore()
                            pill.hide()
                            overlay.setIdle()
                        }
                        return@launch
                    }

                    val heard = Dashes.removed(
                            live?.let { take ->
                                // Should TinyASR fail, GigaAM still has the whole recording.
                                runCatching { take.finish() }
                                    .onFailure { if (!modelManager.isInstalled()) throw it }
                                    .getOrNull()
                            } ?: recognizer.transcribe(audio).also { SharedSpeech.scheduleCloseIfUnused() },
                        )
                    // The Brain may take seconds: meanwhile the field shows all that was said.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) typing?.show(heard.trim(), "")
                    // "Э-э" and "м-м" go before anything else looks at the text.
                    val recognized = if (dropHesitations) Hesitations.removed(heard) else heard
                    // "Писарь, отмена" at the end: nothing goes in (#19 on macOS, the same on the phone).
                    if (Brain.cancelledBody(recognized) != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) typing?.withdraw()
                        withContext(Dispatchers.Main) {
                            keepTakeBefore()
                            pill.hide()
                            overlay.setIdle()
                            notifyUser(ui().getString(R.string.take_canceled))
                        }
                        return@launch
                    }
                    // A password is never sent to a cloud service.
                    val brained = if (focusedNode?.isPassword == true) BrainOutcome(recognized) else applyBrain(recognized)
                    // Only plain dictation is simplified; what the Brain wrote goes in exactly as it is.
                    val styled = if (simpleSyntax && brained.original == null) SimpleSyntax.simplified(brained.text) else brained.text
                    val text = if (noFinalPeriod) SimpleSyntax.withoutFinalPeriod(styled) else styled
                    // What "Вернуть" puts back gets the same ending; an edit that came down to that
                    // one period is no edit at all.
                    val original =
                        brained.original
                            ?.let { if (noFinalPeriod) SimpleSyntax.withoutFinalPeriod(it) else it }
                            ?.takeIf { it != text }
                    val brainFailure = brained.failure
                    val typedLive = typing?.let { inserter.settleLive(it, focusedNode, text) }

                    withContext(
                        Dispatchers.Main,
                    ) {
                        var inserted = false
                        var insertion: TextInserter.Insertion? = null
                        if (text.isBlank()) {
                            keepTakeBefore()
                            notifyUser(
                                ui().getString(
                                    R.string.empty_transcription,
                                ),
                            )
                        } else {
                            when (
                                insertionMode
                            ) {
                                InsertionMode.CLIPBOARD -> {
                                    inserter.putToClipboard(
                                        text,
                                    )
                                    inserted = true
                                }

                                InsertionMode.TEXT_FIELD -> {
                                    insertion =
                                        if (typedLive != null) {
                                            typedLive.insertion
                                        } else {
                                            inserter.insertIntoFocusedField(focusedNode, text, allowPaste = !noClipboard)
                                        }
                                    inserted = insertion != null

                                    if (!inserted) {
                                        keepTakeBefore()
                                        // The text did not go in: it is not left on the clipboard, it is offered on request.
                                        undoShownAt = SystemClock.uptimeMillis()
                                        pillOffersUndo = false
                                        pill.showAction(
                                            ui().getString(if (noClipboard) R.string.no_direct_insert else R.string.paste_failed),
                                            ui().getString(R.string.copy_text),
                                            focusedFieldBounds(),
                                            8000,
                                        ) { inserter.putToClipboard(text) }
                                    } else if (brainFailure == null && original == null) {
                                        pill.hide()
                                    }
                                    if (inserted) {
                                        takePackage = focusedNode?.packageName?.toString() ?: activePackage()
                                        armSendKey()
                                    }
                                    // The column comes next: "Undo" is in it, no separate pill.
                                    val undoInColumn = brainFailure == null && original != null && columnFollows(insertion)
                                    // A password is never sent to a cloud service, by key either.
                                    insertion?.takeIf { !it.node.isPassword && focusedNode?.isPassword != true }?.let {
                                        armBrainKey(it, text, original, brained.label, undoInColumn)
                                    }
                                }
                            }
                        }

                        if (brainFailure != null && text.isNotBlank()) {
                            // The text is in as recognized; say why the Brain did not edit it.
                            notifyUser(ui().getString(R.string.brain_failed, brainFailure), 6000)
                        } else if (inserted && original != null && columnFollows(insertion)) {
                            // "Undo" is in the column that comes next: [armBrainKey] put it there.
                        } else if (inserted && original != null) {
                            offerUndo(text, original, insertion)
                        } else if (insertionMode == InsertionMode.CLIPBOARD && text.isNotBlank()) {
                            notifyUser(ui().getString(R.string.copied_to_clipboard))
                        }
                        overlay.setIdle()
                        // After the button is back at rest: the column goes by where it now is.
                        if (inserted && columnFollows(insertion)) showTakeChoices()
                    }
                } catch (error: Throwable) {
                    withContext(
                        Dispatchers.Main,
                    ) {
                        val message =
                            error.message
                                ?: error.javaClass.simpleName

                        notifyUser(
                            ui().getString(
                                R.string.transcription_error,
                                message,
                            ),
                        )

                        overlay.setIdle()
                    }
                }
            }
    }

    /** What goes into the field; [original] is set when the Brain changed the text, for "Вернуть". */
    private class BrainOutcome(
        val text: String,
        val failure: String? = null,
        val original: String? = null,
        /** What to call [text] when the keys swap versions. */
        val label: Int = R.string.brain_swapped_edited,
    )

    /**
     * Passes the recognized text through the Brain when it is on: a command at the end
     * ("…Писарь, сделай короче") always, every take only with "edit on the fly". Blocking,
     * called off the main thread. On failure returns the text to insert as is and the reason.
     */
    private fun applyBrain(text: String): BrainOutcome {
        val settings = takeSettings()
        if (text.isBlank() || Brain.plainTakes) return BrainOutcome(text)
        val target = brainTarget(settings) ?: return BrainOutcome(text)
        // With voice commands off, "Писарь, …" is ordinary speech.
        val parsed = if (settings.commands) Brain.parseCommand(text) else null
        if (parsed == null && settings.lower == TakeEdit.NONE) return BrainOutcome(text)
        // A failed command still puts in what was said before "Писарь".
        val body = parsed?.first ?: text
        // A short take is fine as dictated: no request, no wait. A command always runs.
        // A translation is wanted however short the take is.
        // So is one's own action: it may be a translation too.
        val own = settings.lower == TakeEdit.CUSTOM
        if (own && settings.lowerAction.isBlank() && parsed == null) return BrainOutcome(text)
        if (parsed == null && settings.lower != TakeEdit.TRANSLATE && !own && Brain.tooShortToEdit(body, settings.skipShort)) return BrainOutcome(text)
        return try {
            val answer =
                Brain.transform(
                    target.provider,
                    target.key,
                    target.model,
                    body,
                    parsed?.second ?: settings.lowerAction.takeIf { own },
                    settings.lower == TakeEdit.SHORTEN,
                    settings.prompts,
                    settings.lowerLanguage.takeIf { settings.lower == TakeEdit.TRANSLATE },
                    settings.translateShort,
                )
            BrainOutcome(answer, original = body.takeIf { it != answer }, label = if (parsed == null) label(settings.lower) else R.string.brain_swapped_edited)
        } catch (error: BrainException) {
            BrainOutcome(body, failure = error.message ?: "")
        } catch (error: Exception) {
            BrainOutcome(body, failure = ui().getString(R.string.brain_failed_unknown))
        }
    }

    /** The service, key and model the Brain is set up with; null when it is not set up. */
    private class BrainTarget(
        val provider: BrainProvider,
        val key: String,
        val model: String,
    )

    private fun brainTarget(settings: SettingsRepository.BrainSettings): BrainTarget? {
        // Switched off on the main list: nothing goes to the Brain.
        if (!settings.on) return null
        val listed = BrainProviders.byId(settings.providerId) ?: return null
        // A local or own server lives at the address the person typed; clouds have theirs in the table.
        val provider = BrainProviders.endpoint(listed, settings.ollamaUrl, settings.customUrl) ?: return null
        val model = settings.model ?: return null
        val key = KeyVault.load(this, provider.id) ?: if (provider.local || provider.custom) "" else return null
        return BrainTarget(provider, key, model)
    }

    /**
     * A dictation in a field: where it went, the words as said, what the dictation put in
     * ([lower], the words themselves or the Brain's version) and, once volume up has made
     * it, that key's own version ([upper]). Volume up swaps the two in the field.
     */
    /** One edit by a button of the column: what it replaced and the text it put in. */
    private class ChoiceStep(
        val choiceId: String,
        val after: String,
        val upper: String?,
        val upperLabel: Int,
        val showsUpper: Boolean,
        /** Set for the edit made right after the dictation: undone, the field gets this back. */
        val before: String? = null,
    )

    private class Take(
        val insertion: TextInserter.Insertion,
        val original: String,
        var lower: String,
        var lowerLabel: Int,
        /** Not a dictation but text the person selected in the field: the column edits only it, never sends. */
        val selection: Boolean = false,
    ) {
        var upper: String? = null
        var upperLabel: Int = R.string.brain_swapped_original
        var showsUpper = false

        /** Buttons after the dictation already used on it: each next one works on the result. */
        val usedChoices = mutableSetOf<String>()

        /** Each edit by a button of the column, newest last: "Undo" takes them back one by one. */
        val steps = ArrayDeque<ChoiceStep>()

        /** A button of the column has edited it at least once, even if undone since. */
        var edited = false

        /** The text in the field now. */
        val shown: String get() = if (showsUpper) upper ?: lower else lower
    }

    private fun label(edit: TakeEdit): Int =
        when (edit) {
            TakeEdit.NONE -> R.string.brain_swapped_original
            TakeEdit.TIDY -> R.string.brain_swapped_tidy
            TakeEdit.SHORTEN -> R.string.brain_swapped_short
            TakeEdit.TRANSLATE -> R.string.brain_swapped_translated
            TakeEdit.CUSTOM -> R.string.brain_swapped_edited
        }

    /** Text just went into a field: for a short while volume up may swap it for another version. */
    private fun armBrainKey(
        insertion: TextInserter.Insertion,
        text: String,
        original: String?,
        label: Int,
        /** The Brain edited the dictation and the column follows: its "Undo" takes the edit back. */
        undoInColumn: Boolean = false,
    ) {
        val take = Take(insertion, original ?: text, text, if (original == null) R.string.brain_swapped_original else label)
        if (undoInColumn && original != null) {
            take.steps.addLast(ChoiceStep(CHOICE_AUTO, text, null, R.string.brain_swapped_original, false, before = original))
        }
        val pkg = focusedNode?.packageName?.toString() ?: activePackage()
        val before = takeBefore?.takeIf { pkg != null && pkg == takeBeforePackage }
        takeBefore = null
        // Takes dictated one after another into the same field make one text: the edits after a
        // dictation (the buttons, volume up) work on all of it.
        lastTake = take
        takePackage = pkg
        if (before != null) joinLater(before, take, 0)
        brainArmedUntil = SystemClock.uptimeMillis() + SEND_KEY_WINDOW_MS
    }

    /**
     * [next] went in right after [before], in the same field, with nothing but the space between
     * them and [before] still as it was: one take for both. Anything typed or changed by hand in
     * between, another field, or a sent message (an empty field) starts anew, so an edit never
     * reaches text the person wrote themselves.
     */
    /**
     * The app shows the new text in its field a moment after it went in: until then the field
     * still reads as before. The join waits for it a little, and only while this take is the last.
     */
    private fun joinLater(
        before: Take,
        take: Take,
        attempt: Int,
    ) {
        if (lastTake !== take || recording) return
        // An edit asked for meanwhile is about this take alone: it stays apart.
        if (brainJob?.isActive == true || take.upper != null || take.steps.any { it.choiceId != CHOICE_AUTO }) return
        val joined = joinTakes(before, take)
        when {
            joined != null -> {
                lastTake = joined
                // "Undo" came with the take after the column went up.
                if (joined.steps.isNotEmpty() && overlay.choicesShown) refreshTakeChoices(joined)
            }
            attempt < JOIN_RETRIES && fieldLagging(take) ->
                mainHandler.postDelayed({ joinLater(before, take, attempt + 1) }, JOIN_RETRY_MS)
        }
    }

    /** The field does not show the new take yet: it is still shorter than the text put in. */
    private fun fieldLagging(take: Take): Boolean {
        val field = inserter.currentText(take.insertion) ?: return false
        return field.length < take.insertion.start + take.lower.length
    }

    private fun joinTakes(
        before: Take,
        next: Take,
    ): Take? {
        if (before.insertion.keyboard || next.insertion.keyboard) return null
        val nextStart = next.insertion.start
        val field = inserter.currentText(next.insertion) ?: return null
        val end = nextStart + next.lower.length
        if (nextStart < 0 || end > field.length || !field.startsWith(next.lower, nextStart)) return null
        // Where the take before ends right before this one, with only a space or a line between.
        // Found by its text: an empty field showing its hint may have reported a wrong start.
        val beforeLength = before.shown.length
        val start =
            (0..2).firstNotNullOfOrNull { gap ->
                val at = nextStart - gap - beforeLength
                at.takeIf { it >= 0 && field.startsWith(before.shown, it) && field.substring(it + beforeLength, nextStart).isBlank() }
            } ?: return null
        val joined =
            Take(
                TextInserter.Insertion(next.insertion.node, start),
                before.original + " " + next.original,
                field.substring(start, end),
                next.lowerLabel,
            )
        // The Brain's edit of the new take can still be taken back: the take before stays as it is.
        next.steps.firstOrNull { it.choiceId == CHOICE_AUTO && it.before != null }?.let { auto ->
            joined.steps.addLast(
                ChoiceStep(CHOICE_AUTO, joined.lower, null, R.string.brain_swapped_original, false, before = field.substring(start, nextStart) + auto.before),
            )
        }
        return joined
    }

    /** Volume up works only on a fresh dictation, in the same app, with the Brain set up; otherwise it is plain volume. */
    private fun brainKeyArmed(): Boolean =
        lastTake != null &&
            lastTake?.selection != true &&
            insertionMode == InsertionMode.TEXT_FIELD &&
            !recording &&
            recordingJob?.isActive != true &&
            brainJob?.isActive != true &&
            SystemClock.uptimeMillis() < brainArmedUntil &&
            takePackage != null &&
            takePackage == activePackage() &&
            !onLockScreen() &&
            findFocusedEditable() != null &&
            brainTarget(brainSettings) != null &&
            upperHasWork()

    /**
     * Whether a press of volume up would change the text. Set to put the words back when the
     * dictation went in as said, it has nothing to do and stays a volume key.
     */
    private fun upperHasWork(): Boolean {
        val take = lastTake ?: return false
        return take.upper != null ||
            takeSettings().upperEdit != null ||
            take.lower != take.original ||
            // Set to the edit volume down makes, which this take went without.
            brainSettings.upper.edit != null
    }

    /**
     * A short press of volume up after a dictation. The first one makes the key's version of
     * the words as said (an edit by the Brain, or the words themselves when the dictation
     * went in edited); the next ones swap it with what the dictation put in, with no new
     * request.
     */
    private fun brainKeyPressed() {
        val take = lastTake ?: return
        if (take.upper != null) {
            showVersion(take, upper = !take.showsUpper)
            return
        }
        // The floating button has its own text after a dictation: volume up goes by that one.
        val settings = takeSettings()
        val edit = settings.upperEdit
        when {
            edit != null -> makeUpperVersion(take, edit, settings.upperLanguage, command = settings.upperAction.takeIf { edit == TakeEdit.CUSTOM })
            take.lower != take.original -> {
                take.upper = take.original
                take.upperLabel = R.string.brain_swapped_original
                showVersion(take, upper = true)
            }
            // The key is set to the edit volume down makes, and this take went without it (a
            // short take is left alone): the key asks for it. Set to "as said", it never does.
            settings.upper.edit != null ->
                takeSettings().let { made ->
                    makeUpperVersion(take, made.lower, made.lowerLanguage, command = made.lowerAction.takeIf { made.lower == TakeEdit.CUSTOM })
                }
            // Nothing to swap; [upperHasWork] keeps the key from getting here.
            else -> Unit
        }
    }

    /** Puts one of the two versions of [take] into the field; the keys work on it for another window. */
    private fun showVersion(
        take: Take,
        upper: Boolean,
        /** The caller says what went wrong itself. */
        quiet: Boolean = false,
    ): Boolean {
        val text = (if (upper) take.upper else take.lower) ?: return false
        if (!inserter.replaceInserted(take.insertion, take.shown, text)) {
            if (!quiet) notifyUser(ui().getString(R.string.brain_key_field_changed), 4000)
            return false
        }
        take.showsUpper = upper
        brainArmedUntil = SystemClock.uptimeMillis() + SEND_KEY_WINDOW_MS
        armSendKey()
        pillOffersUndo = false
        buzz()
        notifyUser(ui().getString(if (upper) take.upperLabel else take.lowerLabel))
        return true
    }

    /**
     * The words as said go through the Brain, and the answer is swapped into the field for
     * what is there, with the usual "Вернуть" above it.
     */
    private fun makeUpperVersion(
        take: Take,
        edit: TakeEdit,
        language: String,
        // The buttons after a dictation work on what is in the field now, one after another;
        // volume up keeps making its version of the words as said.
        body: String = take.original,
        command: String? = null,
        choiceId: String? = null,
    ) {
        val settings = brainSettings
        val target = brainTarget(settings) ?: return
        // One's own action with nothing written for it has nothing to ask.
        if (edit == TakeEdit.CUSTOM && command.isNullOrBlank()) return
        val until = brainArmedUntil
        // One edit at a time, and no sending of a text that is about to change.
        brainArmedUntil = 0L
        sendArmedUntil = 0L
        // A button of the column shows the work on itself; the pill is for volume up.
        if (choiceId == null) pill.showProcessing()
        buzz()
        overlay.setChoicesBusy(true, choiceId)

        brainJob =
            serviceScope.launch(Dispatchers.IO) {
                var failure: String? = null
                val answer =
                    try {
                        Brain
                            .transform(
                                target.provider,
                                target.key,
                                target.model,
                                body,
                                command,
                                edit == TakeEdit.SHORTEN,
                                settings.prompts,
                                language.takeIf { edit == TakeEdit.TRANSLATE },
                                settings.translateShort,
                            ).let { if (noFinalPeriod) SimpleSyntax.withoutFinalPeriod(it) else it }
                    } catch (error: BrainException) {
                        failure = error.message ?: ""
                        null
                    } catch (_: Exception) {
                        failure = ui().getString(R.string.brain_failed_unknown)
                        null
                    }

                withContext(Dispatchers.Main) {
                    overlay.setChoicesBusy(false)
                    // The buttons stay a while longer for the next step, "Send" most of all.
                    if (overlay.choicesShown) scheduleChoicesHide()
                    // A new dictation began meanwhile: this answer is about a text that is no longer the last one.
                    if (lastTake !== take) return@withContext
                    val before = take.shown
                    // The person may have gone to another app meanwhile: nothing is armed for that one.
                    val inFront = takePackage != null && takePackage == activePackage()
                    when {
                        answer == null -> {
                            // The text stays as it was; the keys work on it as before the press.
                            brainArmedUntil = maxOf(until, SystemClock.uptimeMillis() + SEND_KEY_RETRY_MS)
                            if (inFront) armSendKey()
                            notifyUser(ui().getString(R.string.brain_key_failed, failure), 6000)
                        }

                        answer == before -> {
                            if (inFront) armSendKey()
                            notifyUser(ui().getString(R.string.brain_key_unchanged))
                        }

                        !inserter.replaceInserted(take.insertion, before, answer) ->
                            notifyUser(ui().getString(R.string.brain_key_field_changed), 4000)

                        else -> {
                            if (choiceId != null) {
                                take.steps.addLast(ChoiceStep(choiceId, answer, take.upper, take.upperLabel, take.showsUpper))
                                take.edited = true
                                // Used up: the rest of the column works on this result.
                                take.usedChoices += choiceId
                            }
                            take.upper = answer
                            take.upperLabel = if (command != null) R.string.brain_swapped_edited else label(edit)
                            take.showsUpper = true
                            // Another press of volume up puts back what the dictation put in.
                            brainArmedUntil = SystemClock.uptimeMillis() + SEND_KEY_WINDOW_MS
                            if (inFront) armSendKey()
                            if (choiceId != null && overlay.choicesShown) {
                                // "Undo" is in the column now, as one of its buttons.
                                overlay.updateChoices(takeChoiceList(take))
                            } else if (choiceId != null) {
                                // The column went meanwhile: it comes back with "Undo" in it, no pill.
                                // Not over another app, and not over a recording that began meanwhile.
                                if (inFront && !recording) showTakeChoices()
                            } else {
                                offerUndo(answer, before, take.insertion)
                            }
                        }
                    }
                }
            }
    }

    /** When the undo offer went up: our own text change right after must not dismiss it. */
    private var undoShownAt = 0L
    private var pillOffersUndo = false

    /**
     * "Мозг поправил · Вернуть" above the field for a few seconds. A tap puts back what was
     * dictated; if the field changed meanwhile, nothing is touched and the original goes to
     * the clipboard instead.
     */
    private fun offerUndo(
        answer: String,
        original: String,
        insertion: TextInserter.Insertion?,
    ) {
        undoShownAt = SystemClock.uptimeMillis()
        pillOffersUndo = true
        pill.showAction(
            ui().getString(R.string.brain_done),
            ui().getString(R.string.brain_undo),
            focusedFieldBounds(),
            UNDO_OFFER_MS,
        ) {
            // The same swap volume up makes, so the key knows which version is in the field.
            val take = lastTake
            if (take != null && take.insertion === insertion && take.shown == answer) {
                val restored =
                    if (take.showsUpper) {
                        showVersion(take, upper = false, quiet = true)
                    } else if (take.upper == null && takeSettings().upperEdit == null) {
                        // Volume up would have put these words back too: it now swaps them with the edit.
                        take.upper = take.original
                        take.upperLabel = R.string.brain_swapped_original
                        showVersion(take, upper = true, quiet = true).also { if (!it) take.upper = null }
                    } else if (inserter.replaceInserted(take.insertion, take.lower, take.original)) {
                        // The edit is dropped: the words as said are what the dictation put in.
                        take.lower = take.original
                        take.lowerLabel = R.string.brain_swapped_original
                        armSendKey()
                        true
                    } else {
                        false
                    }
                if (!restored) {
                    // The field changed meanwhile: nothing is touched, the text is not lost.
                    inserter.putToClipboard(original)
                    notifyUser(ui().getString(R.string.brain_undo_changed), 4000)
                }
                return@showAction
            }
            val restored = insertion != null && inserter.replaceInserted(insertion, answer, original)
            if (!restored) {
                inserter.putToClipboard(original)
                notifyUser(
                    ui().getString(if (insertion == null) R.string.brain_undo_clipboard else R.string.brain_undo_changed),
                    4000,
                )
            }
        }
        // A long text makes the field taller a moment after it goes in. The offer has to end
        // up above the field, not on top of the text the person wants to read.
        val shownAt = undoShownAt
        for (delay in longArrayOf(150, 500, 1200)) {
            mainHandler.postDelayed({
                if (pillOffersUndo && undoShownAt == shownAt) pill.moveTo(focusedFieldBounds())
            }, delay)
        }
        // The offer makes sense only while the text is still in the field. Once it is sent
        // or wiped there is nothing to put back, and some messengers clear the field after
        // sending without a text-changed event, so the field itself is looked at.
        val probe = answer.trim().take(60)
        val watch =
            object : Runnable {
                var seen = false

                override fun run() {
                    if (!pillOffersUndo || undoShownAt != shownAt || !pill.showsAction) return
                    if (fieldText()?.contains(probe) == true) {
                        seen = true
                    } else if (seen) {
                        pill.hide()
                        return
                    }
                    mainHandler.postDelayed(this, UNDO_WATCH_MS)
                }
            }
        if (probe.isNotEmpty()) mainHandler.postDelayed(watch, UNDO_WATCH_MS)
    }

    /** What the focused field holds right now; a hint shown in an empty field is not text. */
    private fun fieldText(): String? =
        focusedNode?.let { node ->
            try {
                node.refresh()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) "" else node.text?.toString()
            } catch (_: Exception) {
                null
            }
        }

    /**
     * Strings in the language picked in the settings. Taken fresh each time: the service
     * lives for days, and a language switched meanwhile should show up at once.
     */
    private fun ui(): Context {
        brainRussian = AppLanguage.isRussian(this)
        return AppLanguage.wrap(applicationContext)
    }

    /** A look for a new version at start and then every few hours, while the service lives. */
    private val updateCheck =
        object : Runnable {
            override fun run() {
                if (Updates.due(this@GigaPisarAccessibilityService)) {
                    serviceScope.launch(Dispatchers.IO) {
                        Updates
                            .check(
                                this@GigaPisarAccessibilityService,
                            )?.let { Updates.notifyOnce(this@GigaPisarAccessibilityService, it) }
                    }
                }
                mainHandler.postDelayed(this, UPDATE_TICK_MS)
            }
        }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // A foldable opened or closed, or the phone turned: the overlays follow the new screen.
        // It can come before the service is connected, when there are no overlays yet.
        mainHandler.post {
            if (!::overlay.isInitialized) return@post
            overlay.onScreenChanged()
            pill.onScreenChanged()
        }
    }

    override fun onInterrupt() {
        cancelVolumeKeyGesture()
        recording = false
        audioRecorder.cancel()
        dropLive()
        overlay.setIdle()
        pill.hide()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(updateCheck)
        mainHandler.removeCallbacks(leavingCheck)
        mainHandler.removeCallbacks(selectionRunnable)
        cancelVolumeKeyGesture()
        recording = false

        audioRecorder.cancel()
        dropLive()
        if (tinyHolder.isInitialized()) tiny.shutdown()
        typingWorker.shutdown()

        recordingJob?.cancel()

        recycleNode(focusedNode)
        focusedNode = null

        overlay.remove()

        SharedSpeech.serviceGone()

        serviceScope.cancel()

        super.onDestroy()
    }

    /** Errors and hints of the recording flow: on the pill, next to where the text goes. */
    private fun notifyUser(
        text: String,
        millis: Long = 2600,
    ) {
        mainHandler.post { pill.showMessage(text, focusedFieldBounds(), millis) }
    }

    /** The field, with the strip of buttons by it: messages go clear of both. */
    private fun focusedFieldBounds(): Rect? =
        fieldBounds()?.also { field -> overlay.stripBounds?.takeUnless { overlay.choicesSample }?.let(field::union) }

    private fun fieldBounds(): Rect? =
        focusedNode?.let { node ->
            try {
                // The node keeps the size it had when it was found; a field grows as text goes in.
                node.refresh()
                Rect().also(node::getBoundsInScreen)
            } catch (_: Exception) {
                null
            }
        }

    /** A short tick at the start and the end of a recording: dictation without looking at the screen. */
    private fun buzz() {
        if (!vibrationEnabled) return
        try {
            val vibrator =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val manager = getSystemService(VibratorManager::class.java)
                    manager?.defaultVibrator ?: getSystemService(Vibrator::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Vibrator::class.java)
                } ?: return

            if (!vibrator.hasVibrator()) return

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                vibrator.vibrate(30L)
                return
            }

            // areAllEffectsSupported exists since API 30: older devices get the plain pulse.
            val effect =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    when {
                        vibrator.areAllEffectsSupported(VibrationEffect.EFFECT_CLICK) ==
                            Vibrator.VIBRATION_EFFECT_SUPPORT_YES -> {
                            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                        }

                        vibrator.areAllEffectsSupported(VibrationEffect.EFFECT_TICK) ==
                            Vibrator.VIBRATION_EFFECT_SUPPORT_YES -> {
                            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                        }

                        else -> {
                            VibrationEffect.createOneShot(30L, VibrationEffect.DEFAULT_AMPLITUDE)
                        }
                    }
                } else {
                    VibrationEffect.createOneShot(30L, VibrationEffect.DEFAULT_AMPLITUDE)
                }

            // vibrate(effect, VibrationAttributes) exists since API 33.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(
                    effect,
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY),
                )
            } else {
                vibrator.vibrate(effect)
            }
        } catch (_: Exception) {
            // No vibrator: nothing to do.
        }
    }

    /** Opens the app on its setup steps (e.g. the model is missing). */
    private fun openAppForSetup() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        } catch (_: Exception) {
            // The pill already said what to do.
        }
    }

    private fun showToast(text: String) {
        mainHandler.post {
            Toast
                .makeText(
                    this,
                    text,
                    Toast.LENGTH_SHORT,
                ).show()
        }
    }

    private val hideChoicesRunnable =
        Runnable {
            // Not while the Brain works on a button of it: the answer comes back to the column.
            when {
                choicesFolded || !overlay.choicesShown -> Unit
                brainJob?.isActive == true -> scheduleChoicesHide()
                else -> foldTakeChoices()
            }
        }

    private val selectionRunnable = Runnable { offerSelectionEdits() }

    /**
     * Text selected in a field gets the same column as a dictation, without "Send": the Brain's
     * buttons edit only the selected words, "Undo" puts them back. Only plain input fields: there
     * the text we read is the whole text, so writing it back loses nothing.
     */
    private fun offerSelectionEdits() {
        if (recording || recordingJob?.isActive == true || brainJob?.isActive == true) return
        if (!takeChoices.enabled || insertionMode != InsertionMode.TEXT_FIELD || !virtualButtonEnabled) return
        if (hiddenInCurrentApp() || onLockScreen() || brainTarget(brainSettings) == null) return
        val node = findFocusedEditable() ?: return
        val range =
            try {
                if (!node.refresh() || node.isPassword || node.className?.toString() != "android.widget.EditText") return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) return
                val text = node.text?.toString() ?: return
                val from = minOf(node.textSelectionStart, node.textSelectionEnd)
                val to = maxOf(node.textSelectionStart, node.textSelectionEnd)
                if (from < 0 || to > text.length || from == to) null else selectedWords(text, from, to)
            } catch (_: Exception) {
                return
            }
        val current = lastTake
        if (range == null) {
            // The selection is gone before any button was used: so is its column. After an edit or
            // an undo the cursor lands behind the text, and the column stays for the next step.
            if (current?.selection == true && !current.edited && overlay.choicesShown) hideTakeChoices()
            return
        }
        val (start, words) = range
        if (current?.selection == true && overlay.choicesShown && current.insertion.start == start && current.shown == words) {
            // The same words selected again: the same take, its edits and "Undo" kept; folded, it opens.
            if (choicesFolded) {
                choicesFolded = false
                overlay.updateChoices(takeChoiceList(current))
                scheduleChoicesHide()
            }
            return
        }
        val take = Take(TextInserter.Insertion(node, start), words, words, R.string.brain_swapped_original, selection = true)
        lastTake = take
        takeBefore = null
        takePackage = node.packageName?.toString() ?: activePackage()
        takeFromFab = true
        // Nothing is armed for the keys: a volume press after an edit of a selection sends nothing.
        brainArmedUntil = 0L
        sendArmedUntil = 0L
        showTakeChoices()
    }

    /** The selected words without the spaces around them, which an edit would lose; null when there are none. */
    private fun selectedWords(
        text: String,
        from: Int,
        to: Int,
    ): Pair<Int, String>? {
        var start = from
        var end = to
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        return if (start == end) null else start to text.substring(start, end)
    }

    /** The column has folded into the small round button: a tap on it brings the buttons back. */
    private var choicesFolded = false

    /**
     * Ten seconds are not enough to read a long text through: the column does not go away, it
     * folds. It stays by the floating button until the take is done with (a new dictation, the
     * message sent, another app or field).
     */
    private fun foldTakeChoices() {
        choicesFolded = true
        overlay.updateChoices(
            listOf(TakeChoicesView.Choice(CHOICE_MORE, ui().getString(R.string.take_choices_more), 0, primary = false, compact = true)),
        )
    }

    /** The column after a change to the take; folded, it stays folded. */
    private fun refreshTakeChoices(take: Take?) {
        if (!choicesFolded) overlay.updateChoices(takeChoiceList(take))
    }

    /** The message was sent by the app's own button: the field is empty, the take is gone. */
    private val followFieldRunnable = Runnable { overlay.followField() }

    /** The strip is in the way once the person types on: it goes. Our own changes to the field do not count. */
    private fun dropStripOnTyping(event: AccessibilityEvent) {
        if (!choicesFold() || overlay.stripBounds == null || overlay.choicesSample || brainJob?.isActive == true) return
        if (event.packageName?.toString() != takePackage) return
        if (SystemClock.uptimeMillis() - overlay.choicesChangedAt > STRIP_OWN_CHANGE_MS) hideTakeChoices()
    }

    private fun dropChoicesOfSentTake() {
        if (!overlay.choicesShown || overlay.choicesSample || brainJob?.isActive == true) return
        val take = lastTake ?: return
        // An unknown text (the field is gone for a moment, or the take went in by the keyboard) proves nothing.
        if (inserter.currentText(take.insertion)?.isEmpty() == true) hideTakeChoices()
    }

    /**
     * The column of buttons next to the floating button after a dictation by it: "Send" and,
     * with the Brain set up, the edits it can make of the words as said. Each one is in the
     * settings.
     */
    /** The settings the last take went in by: the floating button has its own text after a dictation. */
    private fun takeSettings(): SettingsRepository.BrainSettings = if (takeFromFab) brainSettings.forFab() else brainSettings

    /** A take by the floating button gets the column of buttons after it, if it is on. */
    private fun columnFollows(insertion: TextInserter.Insertion?): Boolean =
        insertion != null && takeFromFab && focusedNode?.isPassword != true &&
            takeChoices.enabled && insertionMode == InsertionMode.TEXT_FIELD

    /** Every button of the plate is the Brain's; without it there is the column with "Send", as before the plate. */
    private fun choicesInStrip(): Boolean = takeChoices.strip && brainTarget(brainSettings) != null

    private fun choicesFold(): Boolean = if (takeChoices.foldChosen) takeChoices.fold else !choicesInStrip()

    private fun showTakeChoices() {
        if (!takeChoices.enabled || insertionMode != InsertionMode.TEXT_FIELD) return
        val list = takeChoiceList(lastTake)
        if (list.isEmpty()) return
        overlay.choicesInStrip = choicesInStrip()
        choicesFolded = false
        // A touch that misses the column leaves it be: it goes with a pick, a new take or the timer.
        overlay.showChoices(list, ::takeChoicePicked, onOutside = {}, onMoved = ::scheduleChoicesHide)
        scheduleChoicesHide()
    }

    /**
     * The column top to bottom: it grows upward from the button, so "Send" is right by it at the
     * bottom and "Undo", once there is something to undo, just above.
     * An edit made by a button leaves the column until undone. So does the edit the dictation
     * itself went in with: asked again, the Brain hands the same text back, and the button would
     * only say "nothing to edit". It returns once "Undo" has put the words as said into the field.
     */
    private fun takeChoiceList(
        take: Take?,
        sample: Boolean = false,
    ): List<TakeChoicesView.Choice> {
        val choices = takeChoices
        val brain = (take != null || sample) && brainTarget(brainSettings) != null
        val wentInAs = take?.lowerLabel?.takeIf { take.steps.any { step -> step.choiceId == CHOICE_AUTO } }
        val list = mutableListOf<TakeChoicesView.Choice>()
        // A selection is edited in place, never sent from here. The plate by the field has the
        // app's own "Send" right next to it.
        val send = choices.send && !choicesInStrip() && take?.selection != true
        if (send) list += TakeChoicesView.Choice(CHOICE_SEND, ui().getString(R.string.take_choice_send), R.drawable.ic_choice_send, true)
        if (brain && choices.tidy && wentInAs != R.string.brain_swapped_tidy) {
            list += TakeChoicesView.Choice(CHOICE_TIDY, ui().getString(R.string.brain_style_tidy), R.drawable.ic_choice_tidy, false)
        }
        if (brain && choices.shorten && wentInAs != R.string.brain_swapped_short) {
            list += TakeChoicesView.Choice(CHOICE_SHORTEN, ui().getString(R.string.brain_style_short), R.drawable.ic_choice_shorten, false)
        }
        if (brain && choices.translate && wentInAs != R.string.brain_swapped_translated) {
            list += TakeChoicesView.Choice(CHOICE_TRANSLATE, ui().getString(R.string.brain_style_translate), R.drawable.ic_choice_translate, false)
        }
        if (brain) {
            choices.custom.forEachIndexed { index, custom ->
                if (custom.enabled) list += TakeChoicesView.Choice(CHOICE_CUSTOM + index, custom.name, R.drawable.ic_choice_custom, false)
            }
        }
        take?.usedChoices?.let { used -> list.removeAll { it.id in used } }
        if (take != null && take.steps.isNotEmpty()) {
            list.add(if (send) 1 else 0, TakeChoicesView.Choice(CHOICE_UNDO, ui().getString(R.string.take_choice_undo), R.drawable.ic_choice_undo, false))
        }
        if (list.isEmpty()) return list
        // Folding by hand, at the far end from "Send" when the column is above the button, so a
        // finger aimed at the fold does not send the message.
        list += TakeChoicesView.Choice(CHOICE_FOLD, ui().getString(R.string.take_choices_fold), 0, primary = false, fold = true)
        return list.reversed()
    }

    /** "Undo" in the column: the last edit by a button goes, the one before is back. */
    private fun undoChoiceStep() {
        val take = lastTake ?: return hideTakeChoices()
        val step = take.steps.removeLastOrNull() ?: return
        take.usedChoices -= step.choiceId
        val now = take.shown
        val back = step.before ?: if (step.showsUpper) step.upper ?: take.lower else take.lower
        if (now == back) {
            // Volume up already put this text back: the step is simply gone.
            overlay.updateChoices(takeChoiceList(take))
            return
        }
        val ok = now == step.after && takePackage == activePackage() && inserter.replaceInserted(take.insertion, now, back)
        if (ok && step.before != null) {
            // The edit of the dictation itself taken back: the field shows it as it was said.
            take.upper = step.before
            take.upperLabel = R.string.brain_swapped_original
            take.showsUpper = true
            armSendKey()
        } else if (ok) {
            take.upper = step.upper
            take.upperLabel = step.upperLabel
            take.showsUpper = step.showsUpper
            armSendKey()
        } else {
            // The field changed meanwhile: nothing is touched, the text is kept in the clipboard.
            take.steps.clear()
            take.usedChoices.clear()
            inserter.putToClipboard(back, transient = true)
            notifyUser(ui().getString(R.string.brain_undo_changed), 4000)
        }
        overlay.updateChoices(takeChoiceList(take))
    }

    private fun scheduleChoicesHide() {
        mainHandler.removeCallbacks(hideChoicesRunnable)
        if (choicesFold()) mainHandler.postDelayed(hideChoicesRunnable, TAKE_CHOICES_MS)
    }

    private fun hideTakeChoices() {
        mainHandler.removeCallbacks(hideChoicesRunnable)
        choicesFolded = false
        if (::overlay.isInitialized) overlay.hideChoices()
    }

    private fun takeChoicePicked(choice: TakeChoicesView.Choice) {
        if (choice.id == CHOICE_MORE) {
            choicesFolded = false
            overlay.updateChoices(takeChoiceList(lastTake))
            scheduleChoicesHide()
            return
        }
        if (choice.id == CHOICE_FOLD) {
            mainHandler.removeCallbacks(hideChoicesRunnable)
            foldTakeChoices()
            return
        }
        if (brainJob?.isActive == true) return
        scheduleChoicesHide()
        if (choice.id == CHOICE_UNDO) {
            undoChoiceStep()
            return
        }
        val edit =
            when (choice.id) {
                CHOICE_TIDY -> TakeEdit.TIDY
                CHOICE_SHORTEN -> TakeEdit.SHORTEN
                CHOICE_TRANSLATE -> TakeEdit.TRANSLATE
                else -> null
            }
        val custom =
            choice.id
                .removePrefix(CHOICE_CUSTOM)
                .takeIf { choice.id.startsWith(CHOICE_CUSTOM) }
                ?.toIntOrNull()
                ?.let { takeChoices.custom.getOrNull(it) }
        if (edit == null && custom == null) {
            hideTakeChoices()
            // Only into the chat the take went to: another app or chat in front gets nothing sent.
            if (takePackage == null || takePackage != activePackage() || onLockScreen() || findFocusedEditable() == null) return
            sendArmedUntil = 0L
            brainArmedUntil = 0L
            if (performSend()) {
                buzz()
                // The message is gone: there is nothing left to put back.
                if (pillOffersUndo && pill.showsAction) pill.hide()
            } else {
                notifyUser(ui().getString(R.string.send_button_missing))
            }
            return
        }
        val take = lastTake
        if (take == null || takePackage != activePackage() || findFocusedEditable() == null) {
            hideTakeChoices()
            notifyUser(ui().getString(R.string.brain_key_field_changed), 4000)
            return
        }
        makeUpperVersion(
            take,
            edit ?: TakeEdit.TIDY,
            takeChoices.language ?: brainSettings.lowerLanguage,
            body = take.shown,
            command = custom?.instruction,
            choiceId = choice.id,
        )
    }

    /**
     * The recording put nothing into the field (a stray tap, "отмена", silence): the take
     * before it is still the last one, and the next dictation joins it as if nothing happened.
     */
    private fun keepTakeBefore() {
        if (lastTake == null) lastTake = takeBefore
        takeBefore = null
    }

    /** Text just went into a field: for a short while a short press of a volume key means "send". */
    private fun armSendKey() {
        if (!sendKeyEnabled || lastTake?.selection == true) return
        sendArmedUntil = SystemClock.uptimeMillis() + SEND_KEY_WINDOW_MS
    }

    private fun activePackage(): String? =
        try {
            rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            null
        }

    /** A key sends only when armed, in the same app, with a field still focused; otherwise it is plain volume. */
    private fun sendKeyArmed(): Boolean =
        sendKeyEnabled &&
            insertionMode == InsertionMode.TEXT_FIELD &&
            !recording &&
            recordingJob?.isActive != true &&
            brainJob?.isActive != true &&
            SystemClock.uptimeMillis() < sendArmedUntil &&
            takePackage != null &&
            takePackage == activePackage() &&
            !onLockScreen() &&
            findFocusedEditable() != null

    /** A short press right after a dictation: tap "Send" for the person. */
    private fun sendWithKey(key: Int) {
        // The press may have waited out the double-press window: the field must still be there.
        if (!sendKeyArmed()) {
            stepVolume(key)
            return
        }
        sendArmedUntil = 0L
        brainArmedUntil = 0L
        hideTakeChoices()
        if (performSend()) {
            buzz()
            // The message is gone: there is nothing left to put back.
            if (pillOffersUndo && pill.showsAction) pill.hide()
        } else {
            // No send button here: the press stays an ordinary volume step, and the pill says why.
            stepVolume(key)
            notifyUser(ui().getString(R.string.send_button_missing))
        }
    }

    /** Taps the app's "Send" button; failing that, the keyboard's send action of a single-line field. */
    private fun performSend(): Boolean {
        val field = findFocusedEditable()
        val root =
            try {
                rootInActiveWindow
            } catch (_: Exception) {
                null
            }
        val bounds =
            field?.let { node ->
                try {
                    Rect().also(node::getBoundsInScreen)
                } catch (_: Exception) {
                    null
                }
            }
        val button = root?.let { SendButton.find(it, bounds) }
        if (button != null) {
            val clicked =
                try {
                    button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (_: Exception) {
                    false
                }
            if (clicked) return true
        }
        if (field != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !field.isMultiLine) {
            return try {
                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    private fun cancelVolumeKeyGesture() {
        mainHandler.removeCallbacks(volumeKeyHoldRunnable)
        cancelPendingVolumeTap()
        heldKey = 0
        volumeKeyHoldTriggered = false
        volumeKeyStartedRecording = false
        swallowedKey = 0
        volumeKeyHandsFree = false
    }

    companion object {
        /** Our own apps with a microphone of their own: Valet and its debug build. */
        private val SIBLING_APPS = setOf("app.valet.assistant", "app.valet.assistant.dev")

        // An ordinary tap lasts 100-200 ms; recording starts only on a deliberate hold.
        private const val VOLUME_RECORDING_HOLD_DELAY_MS = 350L

        /** Sound a person listens to; key clicks and notification sounds are not in the list. */
        private val EXTERNAL_OUTPUT_TYPES =
            setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY,
                AudioDeviceInfo.TYPE_AUX_LINE,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_DOCK,
            )

        /** Players that say what they play: a screen reader's own players do not look like these. */
        private val NAMED_PLAYBACK_USAGES =
            setOf(
                AudioAttributes.USAGE_MEDIA,
                AudioAttributes.USAGE_GAME,
                AudioAttributes.USAGE_VOICE_COMMUNICATION,
            )

        private val PLAYBACK_USAGES = NAMED_PLAYBACK_USAGES + AudioAttributes.USAGE_UNKNOWN

        /** How long a short press waits for a second one: within it the pair means "record hands-free". */
        private const val VOLUME_DOUBLE_TAP_WINDOW_MS = 400L

        /** How long after an insertion a short press still means "send" (or, for volume up, "edit"). */
        private const val SEND_KEY_WINDOW_MS = 20_000L

        // The field catches up with a take within a second or so.
        private const val JOIN_RETRIES = 12
        private const val JOIN_RETRY_MS = 120L

        /** The buttons after a dictation stay this long after the last tap on them. */
        private const val TAKE_CHOICES_MS = 10_000L
        private const val STRIP_FOLLOW_MS = 120L
        private const val STRIP_SETTLE_MS = 450L
        private const val STRIP_OWN_CHANGE_MS = 1200L
        private const val CHOICE_SEND = "send"
        private const val CHOICE_TIDY = "tidy"
        private const val CHOICE_CUSTOM = "custom:"
        private const val CHOICE_UNDO = "undo"
        private const val CHOICE_MORE = "more"
        private const val CHOICE_FOLD = "fold"

        /** How long a selection has to stay put before its column comes: the handles may still move. */
        private const val SELECTION_SETTLE_MS = 600L

        /** Not a button: the edit the Brain made of the dictation itself, for "Undo" to take back. */
        private const val CHOICE_AUTO = "auto"
        private const val CHOICE_SHORTEN = "shorten"
        private const val CHOICE_TRANSLATE = "translate"

        /** After a failed Brain edit the key gets at least this long for another try. */
        private const val SEND_KEY_RETRY_MS = 10_000L

        /** How often a recording checks that the person is still in the app it began in. */
        private const val LEAVING_CHECK_MS = 500L

        /** How long the size preview stays after the slider stops. */
        private const val FAB_PREVIEW_LINGER_MS = 1200L

        /** How often the service wakes to see whether a new version is due (the check itself runs every 6 hours). */
        private const val UPDATE_TICK_MS = 60 * 60 * 1000L

        /** How long "Вернуть" stays offered after a Brain edit. */
        private const val UNDO_OFFER_MS = 6000L

        /** How often the field is checked for the text the undo offer is about. */
        private const val UNDO_WATCH_MS = 300L
    }
}
