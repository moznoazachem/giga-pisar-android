package ru.gigapisar.model

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ru.gigapisar.R
import ru.gigapisar.settings.SettingsRepository
import ru.gigapisar.share.ModelAdoption

/**
 * The model download, kept out of the screen that started it: turning the phone recreates
 * the activity and used to cancel the download with it. The screen only watches [state].
 */
object ModelDownload {
    sealed interface State {
        data object Idle : State

        data class Running(
            val percent: Int,
        ) : State

        data object Done : State

        data class Failed(
            val reason: String,
        ) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    /**
     * Pisar has no model, a trusted app on the phone does: take it without asking, it costs
     * no traffic. Called when the app opens.
     */
    fun adoptIfPossible(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        scope.launch {
            if (tinyJob?.isActive != true) ModelManager(app).clearTinyLeftovers()
            if (ModelManager(app).isNewInstalled() || ModelAdoption.donor(app) == null) return@launch
            start(app, adoptOnly = true)
        }
    }

    /**
     * Starts the download unless one is already running. [adoptOnly]: only the free copy from
     * a trusted app; if that fails nothing is downloaded, the user starts a download himself.
     */
    fun start(
        context: Context,
        adoptOnly: Boolean = false,
    ) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        _state.value = State.Running(0)
        job =
            scope.launch {
                val manager = ModelManager(app)
                _state.value =
                    try {
                        // Valet already has the model on this phone: copy it, no download.
                        val donor = ModelAdoption.donor(app)
                        val adopted =
                            donor != null &&
                                runCatching {
                                    ModelAdoption.adopt(
                                        app,
                                        manager,
                                        donor,
                                    ) { value -> _state.value = State.Running(value) }
                                }.isSuccess
                        if (!adopted && !adoptOnly) manager.download { value -> _state.value = State.Running(value) }
                        if (!adopted && adoptOnly) {
                            State.Idle
                        } else if (!manager.isNewInstalled()) {
                            State.Failed(app.getString(R.string.model_verification_failed))
                        } else {
                            State.Done
                        }
                    } catch (e: Throwable) {
                        failed(app, e)
                    }
            }
    }

    private val _tinyState = MutableStateFlow<State>(State.Idle)

    /** The download of TinyASR, apart from the main model's. */
    val tinyState: StateFlow<State> = _tinyState
    private var tinyJob: Job? = null

    @Volatile
    private var switchToTiny = false

    /** GigaAM was tapped while TinyASR was downloading: it arrives, but dictation stays. */
    fun keepGigaAm() {
        switchToTiny = false
    }

    /** Downloads TinyASR and switches dictation to it once it is whole. */
    fun startTiny(context: Context) {
        switchToTiny = true
        if (tinyJob?.isActive == true) return
        val app = context.applicationContext
        _tinyState.value = State.Running(0)
        tinyJob =
            scope.launch {
                _tinyState.value =
                    try {
                        ModelManager(app).downloadTiny { value -> _tinyState.value = State.Running(value) }
                        // Another model tapped meanwhile is the later choice.
                        if (switchToTiny) SettingsRepository.setTinyAsr(app, true)
                        State.Done
                    } catch (e: Throwable) {
                        failed(app, e)
                    }
            }
    }

    private fun failed(
        app: Context,
        e: Throwable,
    ): State =
        if (e is java.net.UnknownHostException ||
            e is java.net.ConnectException ||
            e is java.net.SocketTimeoutException
        ) {
            // A DNS or connection failure reads like a server problem; it is the phone's network.
            State.Failed(app.getString(R.string.download_no_network))
        } else {
            State.Failed(e.message ?: e.javaClass.simpleName)
        }
}
