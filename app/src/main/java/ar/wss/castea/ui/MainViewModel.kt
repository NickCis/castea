package ar.wss.castea.ui

import ar.wss.castea.R
import android.app.Application
import android.content.Intent
import android.net.wifi.WifiManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ar.wss.castea.CasteaApp
import ar.wss.castea.cast.CastManager
import ar.wss.castea.cast.CastProxyService
import ar.wss.castea.cast.DlnaCapabilities
import ar.wss.castea.cast.DlnaPlaybackStatus
import ar.wss.castea.cast.DlnaResult
import ar.wss.castea.cast.LocalHlsProxy
import ar.wss.castea.core.HttpClients
import ar.wss.castea.core.DiagnosticsLog
import ar.wss.castea.model.RecentLink
import ar.wss.castea.model.StreamInfo
import ar.wss.castea.model.StreamMime
import ar.wss.castea.model.DlnaCastMode
import ar.wss.castea.model.DlnaSource
import ar.wss.castea.model.TvDevice
import ar.wss.castea.model.TvDiscoveryState
import ar.wss.castea.model.TvProtocol
import ar.wss.castea.resolve.LinkExtractor
import ar.wss.castea.resolve.MediaKind
import ar.wss.castea.resolve.StreamResolveException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private val NORMAL_PROXY_END_REASONS = setOf(
    "completed",
    "stopped",
    "stop-called",
    "new-session",
    "new-cast",
    "go-home",
    "user-stop",
    "cast-proxy-stop",
    "cast-cancelled",
    "viewmodel-cleared",
    "attempt-ambiguous",
    "attempt-next",
    "attempt-failed",
    "all-attempts-failed",
    "start-cast-failed",
    "service-notification",
)

sealed interface Screen {
    data object Home : Screen
    data class Resolving(val input: String) : Screen
    data class Failure(
        val input: String,
        val message: String,
        val hint: String? = null,
    ) : Screen
    data class Player(val stream: StreamInfo) : Screen
    data class Browser(val initialUrl: String? = null) : Screen
}

sealed interface TvAction {
    data object Idle : TvAction
    data class Busy(val deviceId: String?, val message: String) : TvAction
    data class Success(val deviceId: String?, val message: String) : TvAction
    data class Failure(val deviceId: String?, val message: String) : TvAction
}

data class TvFallback(
    val deviceId: String,
    val deviceName: String,
    val message: String,
    val canOpenBrowser: Boolean,
    val canPlayDlna: Boolean,
)

data class UiState(
    val screen: Screen = Screen.Home,
    val recents: List<RecentLink> = emptyList(),
    val discovery: TvDiscoveryState = TvDiscoveryState(),
    val tvAction: TvAction = TvAction.Idle,
    val fallback: TvFallback? = null,
    val remotePlaybackDevice: String? = null,
    val remoteDeviceId: String? = null,
    val browserPageUrl: String? = null,
    val browserMedia: StreamInfo? = null,
    val castLocalHlsProxy: Boolean = false,
    val castAttempt: CastAttemptUi? = null,
    val castPrompt: CastPromptUi? = null,
    val dlnaLost: DlnaLostUi? = null,
)

data class DlnaLostUi(
    val device: TvDevice,
    val stream: StreamInfo,
    val positionMs: Long,
    val reason: String,
)

data class CastAttemptUi(
    val deviceId: String,
    val index: Int,
    val total: Int,
    val label: String,
)

data class CastPromptUi(
    val deviceId: String,
    val deviceName: String,
    val label: String,
)

enum class CastDecision {
    NEXT,
    KEEP,
    CANCEL,
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as CasteaApp).container
    private val prefs = container.prefs

    private fun str(id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    private val _ui = MutableStateFlow(
        UiState(
            recents = prefs.recentLinks(),
            castLocalHlsProxy = prefs.castLocalHlsProxy(),
        ),
    )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    val castState: StateFlow<ar.wss.castea.cast.CastUiState> = CastManager.state

    private var resolveJob: Job? = null
    private var discoveryJob: Job? = null
    private var castJob: Job? = null
    private var castDevice: TvDevice? = null
    private var castDecision: CompletableDeferred<CastDecision>? = null
    private val capabilitiesCache = ConcurrentHashMap<String, DlnaCapabilities>()
    private var castProxyJob: Job? = null
    private var castProxyActive = false
    private var castProxySawConnected = false
    private var castProxyStreamKey: String? = null
    private var castProxyUrl: String? = null
    private var dlnaMonitorJob: Job? = null
    private var monitorStartSeconds = 0
    private var monitorLastPositionMs = 0L
    private var monitorProxySessionId: String? = null
    private var monitorStartedAt = 0L

    init {
        viewModelScope.launch {
            CastManager.state.collect { state ->
                if (state.connected) {
                    castProxySawConnected = true
                } else if (castProxySawConnected && castProxyActive) {
                    stopCastLocalProxy()
                }
            }
        }
    }

    fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_VIEW) {
            val data = intent.data
            if (data?.scheme.equals("castea", ignoreCase = true) &&
                data?.host.equals("browse", ignoreCase = true)
            ) {
                openBrowser(data?.getQueryParameter("url"))
                return
            }
        }
        val value = when (intent.action) {
            Intent.ACTION_SEND -> {
                val charSequence = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                charSequence ?: intent.getStringExtra(Intent.EXTRA_TEXT)
            }
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
        if (!value.isNullOrBlank()) open(value)
    }

    fun open(rawInput: String) {
        val input = rawInput.trim()
        if (input.isBlank()) {
            _ui.update {
                it.copy(
                    screen = Screen.Failure("", str(R.string.empty_link_prompt)),
                )
            }
            return
        }

        resolveJob?.cancel()
        _ui.update {
            it.copy(
                screen = Screen.Resolving(input),
                tvAction = TvAction.Idle,
                fallback = null,
                remotePlaybackDevice = null,
                remoteDeviceId = null,
                dlnaLost = null,
                browserPageUrl = null,
                browserMedia = null,
            )
        }

        resolveJob = viewModelScope.launch {
            try {
                val stream = container.resolver.resolve(input)
                prefs.addRecent(RecentLink(url = stream.shareUrl, title = stream.title))
                _ui.update {
                    it.copy(
                        screen = Screen.Player(stream),
                        recents = prefs.recentLinks(),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _ui.update {
                    it.copy(
                        screen = Screen.Failure(
                            input = input,
                            message = error.message ?: str(R.string.resolve_failed_default),
                            hint = (error as? StreamResolveException)?.hint,
                        ),
                    )
                }
            }
        }
    }

    fun openBrowser(initialUrl: String? = null) {
        val browserUrl = normalizeBrowserUrl(initialUrl)
        resolveJob?.cancel()
        stopCastLocalProxy()
        CastManager.setPending(null)
        _ui.update {
            it.copy(
                screen = Screen.Browser(browserUrl),
                browserPageUrl = browserUrl,
                browserMedia = null,
                tvAction = TvAction.Idle,
                fallback = null,
            )
        }
    }

    fun onBrowserPageStarted(url: String) {
        if (ui.value.screen !is Screen.Browser) return
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        _ui.update {
            it.copy(
                browserPageUrl = url,
                browserMedia = null,
            )
        }
        stopCastLocalProxy()
        CastManager.setPending(null)
    }

    fun onBrowserPageChanged(url: String) {
        if (ui.value.screen !is Screen.Browser) return
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        _ui.update { it.copy(browserPageUrl = url) }
    }

    fun onBrowserMediaDetected(url: String, kind: MediaKind) {
        if (ui.value.screen !is Screen.Browser) return
        val source = ui.value.browserPageUrl ?: url
        val host = LinkExtractor.origin(source)
            ?.removePrefix("https://")
            ?.removePrefix("http://")
            ?.trim()
            .orEmpty()
        val contentType = when (kind) {
            MediaKind.HLS -> StreamMime.HLS
            MediaKind.DASH -> StreamMime.DASH
            else -> null
        }
        val candidate = StreamInfo.direct(url, title = host, contentType = contentType)
        if (!BrowserMediaPolicy.shouldReplace(ui.value.browserMedia, candidate)) return
        _ui.update { it.copy(browserMedia = candidate) }
    }

    fun clearBrowserMedia() {
        _ui.update { it.copy(browserMedia = null) }
        stopCastLocalProxy()
        CastManager.setPending(null)
    }

    fun retry() {
        val failure = ui.value.screen as? Screen.Failure ?: return
        open(failure.input)
    }

    fun cancelResolution() {
        resolveJob?.cancel()
        _ui.update { it.copy(screen = Screen.Home) }
    }

    fun goHome() {
        if (castJob?.isActive == true) {
            cancelCast()
        }
        stopDlnaMonitor()
        resolveJob?.cancel()
        CastManager.setPending(null)
        stopCastLocalProxy()
        if (ui.value.remotePlaybackDevice == null) {
            stopLocalProxy("go-home")
        }
        _ui.update {
            it.copy(
                screen = Screen.Home,
                tvAction = TvAction.Idle,
                fallback = null,
                remotePlaybackDevice = null,
                remoteDeviceId = null,
                dlnaLost = null,
                browserPageUrl = null,
                browserMedia = null,
            )
        }
    }

    fun clearRecents() {
        prefs.clearRecents()
        _ui.update { it.copy(recents = emptyList()) }
    }

    fun removeRecent(url: String) {
        prefs.removeRecent(url)
        _ui.update { it.copy(recents = prefs.recentLinks()) }
    }

    fun setCastLocalHlsProxy(value: Boolean) {
        prefs.setCastLocalHlsProxy(value)
        _ui.update { it.copy(castLocalHlsProxy = value) }
        if (value && ui.value.remotePlaybackDevice != null) {
            stopRemotePlayback()
        }
        prepareCast(activeStream())
    }

    // --------------------------------------------------------------- discovery

    fun refreshDevices() {
        if (discoveryJob?.isActive == true) return
        _ui.update {
            it.copy(discovery = it.discovery.copy(loading = true, error = null))
        }
        discoveryJob = viewModelScope.launch {
            try {
                val devices = container.discovery.discover()
                _ui.update {
                    it.copy(
                        discovery = TvDiscoveryState(devices = devices, loading = false),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _ui.update {
                    it.copy(
                        discovery = it.discovery.copy(
                            loading = false,
                            error = error.message ?: str(R.string.discovery_failed_default),
                        ),
                    )
                }
            }
        }
    }

    suspend fun addManualTv(host: String, protocol: TvProtocol): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val manual = container.discovery.identifyManual(host, protocol)
                prefs.addManualTv(manual)
                val device = container.discovery.manualDevice(manual)
                if (device != null) {
                    withContext(Dispatchers.Main) {
                        _ui.update { state ->
                            val devices = (state.discovery.devices.filterNot { it.host == device.host } + device)
                                .sortedWith(deviceComparator)
                            state.copy(
                                discovery = state.discovery.copy(
                                    devices = devices,
                                    loading = false,
                                    error = null,
                                ),
                            )
                        }
                    }
                }
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }

    fun removeManualTv(host: String) {
        prefs.removeManualTv(host)
        _ui.update { state ->
            state.copy(
                discovery = state.discovery.copy(
                    devices = state.discovery.devices.filterNot {
                        it.host == host && it.manual && !it.supportsDlna
                    },
                ),
            )
        }
    }

    // ----------------------------------------------------------------- actions

    fun castTo(device: TvDevice) {
        if (ui.value.tvAction is TvAction.Busy) return
        if (device.supportsDlna) {
            val stream = activeStream() ?: return
            startDlnaCast(
                device,
                stream,
                DlnaCastMode.AUTO,
                DlnaSource.AUTO,
                null,
            )
            return
        }
        withActiveStream { stream ->
            when {
                device.supportsSamsung -> openSamsungNow(device, stream)
                device.supportsLg -> openLgNow(device, stream)
                else -> failAction(device, str(R.string.tv_no_cast_method))
            }
        }
    }

    fun openOnSamsung(device: TvDevice) {
        if (ui.value.tvAction is TvAction.Busy) return
        withActiveStream { stream -> openSamsungNow(device, stream) }
    }

    fun openOnLg(device: TvDevice) {
        if (ui.value.tvAction is TvAction.Busy) return
        withActiveStream { stream -> openLgNow(device, stream) }
    }

    fun playOnDlna(
        device: TvDevice,
        mode: DlnaCastMode = DlnaCastMode.AUTO,
        source: DlnaSource = DlnaSource.AUTO,
        startSeconds: Int? = null,
    ) {
        if (ui.value.tvAction is TvAction.Busy) return
        val stream = activeStream() ?: return
        startDlnaCast(device, stream, mode, source, startSeconds)
    }

    fun retryFallbackDlna() {
        val fallback = ui.value.fallback ?: return
        val device = findDevice(fallback.deviceId) ?: return
        _ui.update { it.copy(fallback = null) }
        openOnDlna(device)
    }

    fun fallbackOpenBrowser() {
        val fallback = ui.value.fallback ?: return
        val device = findDevice(fallback.deviceId) ?: return
        _ui.update { it.copy(fallback = null) }
        when {
            device.supportsSamsung -> openOnSamsung(device)
            device.supportsLg -> openOnLg(device)
            else -> failAction(device, str(R.string.tv_no_browser))
        }
    }

    fun dismissFallback() {
        _ui.update { it.copy(fallback = null) }
    }

    fun clearRemotePlayback() {
        stopDlnaMonitor()
        _ui.update { it.copy(remotePlaybackDevice = null, remoteDeviceId = null) }
    }

    fun resumeDlnaLost() {
        val lost = ui.value.dlnaLost ?: return
        _ui.update { it.copy(dlnaLost = null) }
        playOnDlna(
            lost.device,
            DlnaCastMode.AUTO,
            DlnaSource.AUTO,
            (lost.positionMs / 1000L).toInt().coerceAtLeast(0),
        )
    }

    fun dismissDlnaLost() {
        _ui.update { it.copy(dlnaLost = null) }
    }

    fun stopRemotePlayback() {
        stopDlnaMonitor()
        castDecision?.complete(CastDecision.CANCEL)
        castDecision = null
        castJob?.cancel()
        castJob = null
        castDevice = null
        val device = ui.value.remoteDeviceId?.let(::findDevice)
        _ui.update {
            it.copy(
                remotePlaybackDevice = null,
                remoteDeviceId = null,
                castAttempt = null,
                castPrompt = null,
                dlnaLost = null,
            )
        }
        if (device?.supportsDlna == true) {
            viewModelScope.launch { container.dlna.stop(device) }
        }
        if (CastManager.state.value.connected) {
            CastManager.stopCasting()
        }
        stopCastLocalProxy()
        stopLocalProxy("user-stop")
    }

    fun prepareCast(stream: StreamInfo?) {
        castProxyJob?.cancel()
        castProxyJob = null
        if (stream == null) {
            stopCastLocalProxy()
            CastManager.setPending(null)
            return
        }
        val useProxy = ui.value.castLocalHlsProxy && stream.directHlsUrl != null
        if (!useProxy) {
            stopCastLocalProxy()
            CastManager.setPending(stream)
            return
        }
        castProxyJob = viewModelScope.launch {
            val key = stream.playbackUrl
            if (castProxyActive && castProxyStreamKey == key && castProxyUrl != null) {
                CastManager.setPending(stream.copy(hlsProxyUrl = castProxyUrl))
                return@launch
            }
            if (ui.value.remotePlaybackDevice != null) {
                DiagnosticsLog.add("chromecast HLS proxy skipped: DLNA cast active")
                CastManager.setPending(stream)
                return@launch
            }
            try {
                CastProxyService.start(getApplication(), "Chromecast")
                val session = container.hlsProxy.start(stream)
                castProxyActive = true
                castProxySawConnected = CastManager.state.value.connected
                castProxyStreamKey = key
                castProxyUrl = session.masterUrl
                DiagnosticsLog.add(
                    "chromecast local HLS proxy ${session.masterUrl}",
                )
                CastManager.setPending(stream.copy(hlsProxyUrl = session.masterUrl))
            } catch (error: Exception) {
                DiagnosticsLog.add(
                    "chromecast local HLS proxy failed: ${error.message}",
                )
                HttpClients.logFailure("CastLocalProxy", error)
                CastProxyService.stop(getApplication())
                castProxyActive = false
                castProxyStreamKey = null
                castProxyUrl = null
                CastManager.setPending(stream)
            }
        }
    }

    private fun stopCastLocalProxy() {
        castProxyJob?.cancel()
        castProxyJob = null
        if (!castProxyActive) return
        castProxyActive = false
        castProxySawConnected = false
        castProxyStreamKey = null
        castProxyUrl = null
        if (ui.value.remotePlaybackDevice == null) stopLocalProxy("cast-proxy-stop")
    }

    fun positionFor(key: String): Long = prefs.position(key)

    fun savePosition(key: String, positionMs: Long) {
        prefs.savePosition(key, positionMs)
    }

    fun clearPosition(key: String) {
        prefs.clearPosition(key)
    }

    // ----------------------------------------------------------------- private

    private fun activeStream(): StreamInfo? =
        (ui.value.screen as? Screen.Player)?.stream
            ?: ui.value.browserMedia

    private fun withActiveStream(block: suspend (StreamInfo) -> Unit) {
        val stream = activeStream() ?: return
        viewModelScope.launch { block(stream) }
    }

    private suspend fun runDlnaCast(
        device: TvDevice,
        stream: StreamInfo,
        mode: DlnaCastMode,
        source: DlnaSource,
        startSeconds: Int?,
    ) {
        stopDlnaMonitor()
        _ui.update {
            it.copy(
                tvAction = TvAction.Busy(device.id, str(R.string.preparing_device, device.name)),
                fallback = null,
                castAttempt = null,
                castPrompt = null,
                dlnaLost = null,
            )
        }
        stopLocalProxy("new-cast")
        logNetworkSnapshot()

        val start = startSeconds?.coerceAtLeast(0) ?: 0
        val capabilities = capabilitiesCache[device.host]
            ?: runCatching { container.dlna.capabilities(device) }.getOrNull()
                ?.also { capabilitiesCache[device.host] = it }
        val attempts = buildDlnaAttempts(
            device,
            stream,
            mode,
            source,
            start,
            capabilities,
        )
        android.util.Log.i(
            "DlnaCast",
            "mode=$mode source=$source start=$start " +
                "caps=${capabilities?.let { "hls=${it.supportsHls} ts=${it.supportsTs} " +
                    "mp4=${it.supportsMp4} https=${it.supportsHttps}" } ?: "unknown"} " +
                "attempts=" + attempts.joinToString { it.kind.id },
        )
        DiagnosticsLog.add(
            "cast device=${device.name} model=${device.model} mode=$mode " +
                "source=$source start=$start caps=${capabilities?.let { "hls=${it.supportsHls} " +
                    "ts=${it.supportsTs} mp4=${it.supportsMp4} https=${it.supportsHttps}" } ?: "unknown"} " +
                "attempts=" + attempts.joinToString { it.kind.id } +
                " stream=${DiagnosticsLog.redactUrl(stream.playbackUrl)}",
        )
        attempts.forEach { attempt ->
            DiagnosticsLog.add(
                "plan ${attempt.kind.id} " +
                    "url=${DiagnosticsLog.redactUrl(attempt.url) ?: "proxy local"} " +
                    "mime=${attempt.mime ?: "-"} seekable=${attempt.seekable} " +
                    "verify=${attempt.verify}",
            )
        }
        if (attempts.isEmpty()) {
            val message = when {
                source != DlnaSource.AUTO ->
str(R.string.source_unavailable)
                capabilities?.hasInfo == true ->
str(R.string.no_compatible_method)
                else -> str(R.string.no_source)
            }
            DiagnosticsLog.add("no attempts: $message")
            failDlna(device, message)
            return
        }

        var lastError: String? = null
        for ((index, attempt) in attempts.withIndex()) {
            DiagnosticsLog.add("attempt ${index + 1}/${attempts.size} ${attemptLabel(attempt.kind)}")
            _ui.update {
                it.copy(
                    tvAction = TvAction.Busy(
                        device.id,
str(R.string.probing_attempt, index + 1, attempts.size, attemptLabel(attempt.kind)),
                    ),
                    castAttempt = CastAttemptUi(
                        deviceId = device.id,
                        index = index + 1,
                        total = attempts.size,
                        label = attemptLabel(attempt.kind),
                    ),
                )
            }

            var url: String? = null
            var mime: String? = null
            var seekable = attempt.seekable
            var verify = attempt.verify
            try {
                when (attempt.kind) {
                    DlnaAttemptKind.LOCAL_FILE -> {
                        val local = startFileProxy(
                            attempt.url ?: throw IllegalStateException("Falta la URL del archivo."),
                            attempt.mime ?: "video/mpeg",
                            device.name,
                        ) ?: throw IllegalStateException("No se pudo iniciar el proxy HTTP local.")
                        url = local.first
                        mime = local.second
                        seekable = true
                    }

                    DlnaAttemptKind.LOCAL_TS -> {
                        CastProxyService.start(getApplication(), device.name)
                        val session = container.hlsProxy.startTs(stream, start)
                        url = session.tsUrl
                        mime = "video/mpeg"
                        seekable = false
                    }

                    DlnaAttemptKind.LOCAL_HLS -> {
                        CastProxyService.start(getApplication(), device.name)
                        val session = container.hlsProxy.start(stream)
                        url = session.masterUrl
                        mime = StreamMime.CAST_HLS
                        seekable = false
                    }

                    else -> {
                        url = attempt.url
                        mime = attempt.mime
                    }
                }

                val result = container.dlna.playCandidate(
                    device = device,
                    stream = stream,
                    url = url ?: throw IllegalStateException("Candidato sin URL."),
                    mimeType = mime ?: "video/mpeg",
                    seekable = seekable,
                    timeSeek = attempt.kind == DlnaAttemptKind.LOCAL_FILE &&
                        (mime == "video/mpeg" || mime == "video/mp2t"),
                    verifyPlayback = verify,
                )

                if (result.ambiguous) {
                    val autoNext = index < attempts.lastIndex &&
                        source == DlnaSource.AUTO
                    if (autoNext) {
                        lastError = str(R.string.cast_not_confirmed, attemptLabel(attempt.kind))
                        DiagnosticsLog.add(
                            "ambiguous ${attemptLabel(attempt.kind)}: auto-next",
                        )
                        stopLocalProxy("attempt-ambiguous")
                        if (!container.dlna.isResponsive(device)) {
                            DiagnosticsLog.add("TV unresponsive after ambiguous attempt")
                            failDlna(
                                device,
str(R.string.tv_unresponsive),
                            )
                            return
                        }
                        continue
                    }
                    when (askCastDecision(device, attemptLabel(attempt.kind))) {
                        CastDecision.KEEP -> {
                            savePreferredDlnaMethod(device, stream, attempt.kind)
                            markDlnaSuccess(device, result)
                            startDlnaMonitor(device, stream, start)
                            return
                        }

                        CastDecision.NEXT -> {
                            lastError = str(R.string.cast_not_confirmed, attemptLabel(attempt.kind))
                            stopLocalProxy("attempt-next")
                            if (!container.dlna.isResponsive(device)) {
                                DiagnosticsLog.add("TV unresponsive after user NEXT")
                                failDlna(
                                    device,
str(R.string.tv_unresponsive),
                                )
                                return
                            }
                            continue
                        }

                        CastDecision.CANCEL -> {
                            finishCancelled(device)
                            return
                        }
                    }
                }

                savePreferredDlnaMethod(device, stream, attempt.kind)
                markDlnaSuccess(device, result)
                startDlnaMonitor(device, stream, start)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastError = error.message ?: error.javaClass.simpleName
                DiagnosticsLog.add("attempt failed ${attemptLabel(attempt.kind)}: $lastError")
                HttpClients.logFailure("DlnaAttempt", error)
                stopLocalProxy("attempt-failed")
                if (!container.dlna.isResponsive(device)) {
                    DiagnosticsLog.add("TV unresponsive after failed attempt")
                    failDlna(
                        device,
str(R.string.tv_unresponsive),
                    )
                    return
                }
            }
        }

        stopLocalProxy("all-attempts-failed")
        failDlna(
            device,
            buildString {
                append(str(R.string.tv_no_play))
                if (!lastError.isNullOrBlank()) append(" ").append(str(R.string.tv_no_play_last, lastError))
            },
        )
    }

    private fun startDlnaCast(
        device: TvDevice,
        stream: StreamInfo,
        mode: DlnaCastMode,
        source: DlnaSource,
        startSeconds: Int?,
    ) {
        castJob?.cancel()
        castDecision?.complete(CastDecision.CANCEL)
        castDecision = null
        castDevice = device
        castJob = viewModelScope.launch {
            try {
                runDlnaCast(device, stream, mode, source, startSeconds)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                stopLocalProxy("start-cast-failed")
                failDlna(device, error.message ?: str(R.string.cast_send_failed))
            }
        }
    }

    private suspend fun askCastDecision(device: TvDevice, label: String): CastDecision {
        val deferred = CompletableDeferred<CastDecision>()
        castDecision = deferred
        DiagnosticsLog.add("ambiguous ${device.name} with $label; asking user")
        _ui.update {
            it.copy(
                tvAction = TvAction.Busy(
                    device.id,
                    str(R.string.cast_prompt_message, label),
                ),
                castPrompt = CastPromptUi(
                    deviceId = device.id,
                    deviceName = device.name,
                    label = label,
                ),
            )
        }
        return try {
            deferred.await()
        } finally {
            castDecision = null
            _ui.update { it.copy(castPrompt = null) }
        }
    }

    fun resolveCastPrompt(decision: CastDecision) {
        val deferred = castDecision ?: return
        castDecision = null
        _ui.update { it.copy(castPrompt = null) }
        deferred.complete(decision)
    }

    fun cancelCast() {
        castDecision?.complete(CastDecision.CANCEL)
        castDecision = null
        castJob?.cancel()
        castJob = null
        val device = castDevice ?: ui.value.remoteDeviceId?.let(::findDevice)
        castDevice = null
        stopLocalProxy("cast-cancelled")
        if (device != null) {
            viewModelScope.launch { runCatching { container.dlna.stop(device) } }
        }
        _ui.update {
            it.copy(
                tvAction = TvAction.Idle,
                castAttempt = null,
                castPrompt = null,
                dlnaLost = null,
            )
        }
    }

    private fun finishCancelled(device: TvDevice) {
        stopDlnaMonitor()
        stopLocalProxy("cast-cancelled")
        viewModelScope.launch { runCatching { container.dlna.stop(device) } }
        castDevice = null
        _ui.update {
            it.copy(
                tvAction = TvAction.Idle,
                castAttempt = null,
                castPrompt = null,
                dlnaLost = null,
            )
        }
    }

    private fun savePreferredDlnaMethod(
        device: TvDevice,
        stream: StreamInfo,
        kind: DlnaAttemptKind,
    ) {
        prefs.setPreferredDlnaMethod(preferenceKey(device, stream), kind.id)
        DiagnosticsLog.add(
            "preferred ${device.name} ${streamClass(stream)}=${kind.id}",
        )
    }

    fun clearPreferredDlnaMethod(device: TvDevice) {
        val stream = activeStream() ?: return
        prefs.clearPreferredDlnaMethod(preferenceKey(device, stream))
        DiagnosticsLog.add("cleared preferred ${device.name} ${streamClass(stream)}")
    }

    fun diagnosticsText(): String {
        val app = getApplication<Application>()
        val version = runCatching {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName
        }.getOrNull()
        val stream = activeStream()
        val device = ui.value.remoteDeviceId?.let(::findDevice)
            ?: ui.value.discovery.devices.firstOrNull { it.supportsDlna }
        return buildString {
            appendLine("Castea ${version ?: "?"}")
            appendLine(
                "device=${device?.brand} model=${device?.model} name=${device?.name} " +
                    "host=${device?.host}",
            )
            appendLine("castLocalHlsProxy=${ui.value.castLocalHlsProxy}")
            if (device != null && stream != null) {
                appendLine(
                    "preferred=${prefs.preferredDlnaMethod(preferenceKey(device, stream))}",
                )
            }
            appendLine("stream=${DiagnosticsLog.redactUrl(stream?.playbackUrl)}")
            appendLine(
                "page=${DiagnosticsLog.redactUrl(stream?.pageUrl ?: stream?.sourceInput)}",
            )
            appendLine("---")
            append(DiagnosticsLog.snapshot())
        }
    }

    private fun deviceKey(device: TvDevice): String =
        "${device.brand.name}:${device.model ?: device.name}".lowercase()

    private fun preferenceKey(device: TvDevice, stream: StreamInfo): String =
        "${deviceKey(device)}|${streamClass(stream)}"

    private fun streamClass(stream: StreamInfo): String = when {
        stream.directHlsUrl != null -> "hls"
        stream.mp4Url != null -> "mp4"
        isTsMime(stream.fileMimeType) -> "ts"
        stream.fileUrl != null -> "file:${stream.fileMimeType ?: "unknown"}"
        else -> "other"
    }

    private fun buildDlnaAttempts(
        device: TvDevice,
        stream: StreamInfo,
        mode: DlnaCastMode,
        source: DlnaSource,
        start: Int,
        capabilities: DlnaCapabilities?,
    ): List<DlnaAttempt> {
        val hls = stream.directHlsUrl?.takeIf { it.isNotBlank() }
        val fileUrl = stream.fileUrl?.takeIf { it.isNotBlank() }
        val fileMime = stream.fileMimeType
        val mp4 = stream.mp4Url?.takeIf { it.isNotBlank() }
        val serverTs = fileUrl?.takeIf { isTsMime(fileMime) }
        val serverFile = fileUrl?.takeIf { !isTsMime(fileMime) }
        val directFileUrl = serverTs ?: serverFile ?: mp4
        val directFileIsHttps = directFileUrl?.startsWith("https://", true) == true

        if (start > 0) {
            return if (hls != null) {
                listOf(DlnaAttempt(DlnaAttemptKind.LOCAL_TS, seekable = false, verify = true))
            } else {
                emptyList()
            }
        }

        val useCaps = capabilities?.hasInfo == true
        val allowDirect = mode != DlnaCastMode.PROXY
        val allowLocal = mode != DlnaCastMode.DIRECT
        val directFiles = mutableListOf<DlnaAttempt>()
        val localFiles = mutableListOf<DlnaAttempt>()
        val directHls = mutableListOf<DlnaAttempt>()
        val localTs = mutableListOf<DlnaAttempt>()
        val localHls = mutableListOf<DlnaAttempt>()

        if (allowDirect) {
            if ((source == DlnaSource.AUTO || source == DlnaSource.SERVER_TS) &&
                serverTs != null
            ) {
                directFiles += DlnaAttempt(
                    DlnaAttemptKind.SERVER_TS,
                    url = serverTs,
                    mime = "video/mpeg",
                    seekable = true,
                    verify = true,
                )
            }
            if ((source == DlnaSource.AUTO || source == DlnaSource.FILE) &&
                serverFile != null
            ) {
                directFiles += DlnaAttempt(
                    DlnaAttemptKind.SERVER_FILE,
                    url = serverFile,
                    mime = dlnaMime(fileMime),
                    seekable = true,
                    verify = true,
                )
            }
            if ((source == DlnaSource.AUTO || source == DlnaSource.FILE) &&
                mp4 != null
            ) {
                directFiles += DlnaAttempt(
                    DlnaAttemptKind.MP4,
                    url = mp4,
                    mime = StreamMime.MP4,
                    seekable = true,
                    verify = true,
                )
            }
            if ((source == DlnaSource.AUTO || source == DlnaSource.HLS) &&
                hls != null
            ) {
                directHls += DlnaAttempt(
                    DlnaAttemptKind.SERVER_HLS,
                    url = hls,
                    mime = "application/vnd.apple.mpegurl",
                    seekable = false,
                    verify = true,
                )
            }
        }

        if (allowLocal) {
            if ((source == DlnaSource.AUTO || source == DlnaSource.SERVER_TS) &&
                serverTs != null
            ) {
                localFiles += DlnaAttempt(
                    DlnaAttemptKind.LOCAL_FILE,
                    url = serverTs,
                    mime = "video/mpeg",
                    seekable = true,
                    verify = true,
                )
            }
            if ((source == DlnaSource.AUTO || source == DlnaSource.FILE) &&
                serverFile != null
            ) {
                localFiles += DlnaAttempt(
                    DlnaAttemptKind.LOCAL_FILE,
                    url = serverFile,
                    mime = dlnaMime(fileMime),
                    seekable = true,
                    verify = true,
                )
            }
            if ((source == DlnaSource.AUTO || source == DlnaSource.FILE) &&
                mp4 != null
            ) {
                localFiles += DlnaAttempt(
                    DlnaAttemptKind.LOCAL_FILE,
                    url = mp4,
                    mime = StreamMime.MP4,
                    seekable = true,
                    verify = true,
                )
            }
            if ((source == DlnaSource.AUTO ||
                    source == DlnaSource.HLS ||
                    source == DlnaSource.LOCAL_TS) && hls != null
            ) {
                localTs += DlnaAttempt(DlnaAttemptKind.LOCAL_TS, seekable = false, verify = true)
            }
            if ((source == DlnaSource.AUTO || source == DlnaSource.HLS) &&
                hls != null
            ) {
                localHls += DlnaAttempt(DlnaAttemptKind.LOCAL_HLS, seekable = false, verify = true)
            }
        }

        fun supported(attempt: DlnaAttempt): Boolean {
            if (!useCaps) return true
            val caps = capabilities!!
            return when (attempt.kind) {
                DlnaAttemptKind.SERVER_TS,
                DlnaAttemptKind.SERVER_FILE,
                DlnaAttemptKind.MP4,
                DlnaAttemptKind.SERVER_HLS,
                -> caps.supportsUrl(attempt.url.orEmpty(), attempt.mime)

                DlnaAttemptKind.LOCAL_FILE -> caps.supports(attempt.mime)
                DlnaAttemptKind.LOCAL_TS -> caps.supportsTs
                DlnaAttemptKind.LOCAL_HLS -> caps.supportsHls
            }
        }

        val ordered = if (useCaps) {
            // Prefer what the TV advertises. In automatic mode never send an
            // unsupported HLS/HTTPS URL: Samsung renderers can hang. An
            // explicit source still forces when there is no supported option.
            val allDirect = directFiles + directHls
            val allLocal = buildList {
                if (capabilities!!.supportsHls) addAll(localHls)
                addAll(localFiles)
                addAll(localTs)
                if (!capabilities.supportsHls) addAll(localHls)
            }
            val all = allDirect + allLocal
            val supported = all.filter(::supported)
            all.filterNot(::supported).forEach { attempt ->
                DiagnosticsLog.add(
                    "skip ${attempt.kind.id}: no anunciado por la TV " +
                        "(url=${DiagnosticsLog.redactUrl(attempt.url) ?: "proxy local"})",
                )
            }
            when {
                supported.isNotEmpty() -> supported
                source == DlnaSource.AUTO -> emptyList()
                else -> {
                    DiagnosticsLog.add(
                        "forcing ${all.joinToString { it.kind.id }}: " +
                            "fuente explícita sin métodos anunciados",
                    )
                    all
                }
            }
        } else {
            mutableListOf<DlnaAttempt>().apply {
                val directFilesFirst = directFileUrl != null && !directFileIsHttps
                if (allowDirect && directFilesFirst) addAll(directFiles)
                if (allowLocal) {
                    addAll(localFiles)
                    addAll(localTs)
                    addAll(localHls)
                }
                if (allowDirect && !directFilesFirst) addAll(directFiles)
                if (allowDirect) addAll(directHls)
            }
        }

        val distinct = ordered.distinctBy { it.kind.id to it.url }
        val key = preferenceKey(device, stream)
        val preferred = prefs.preferredDlnaMethod(key)
        val index = distinct.indexOfFirst { it.kind.id == preferred }
        if (preferred != null && index < 0) {
            DiagnosticsLog.add("preferred $preferred ignored: no está en el plan")
            if (mode == DlnaCastMode.AUTO &&
                source == DlnaSource.AUTO &&
                useCaps
            ) {
                prefs.clearPreferredDlnaMethod(key)
                DiagnosticsLog.add("preferred $preferred cleared: no compatible con caps")
            }
        }
        return if (index > 0) {
            DiagnosticsLog.add("preferred $preferred moved first")
            distinct.toMutableList().apply { add(0, removeAt(index)) }
        } else {
            distinct
        }
    }

    private fun isTsMime(mime: String?): Boolean =
        mime?.contains("mp2t", ignoreCase = true) == true ||
            mime?.contains("mpeg", ignoreCase = true) == true

    private fun dlnaMime(mime: String?): String = when {
        mime == null -> "video/mpeg"
        isTsMime(mime) -> "video/mpeg"
        else -> mime
    }

    private enum class DlnaAttemptKind(val id: String, val labelRes: Int) {
        SERVER_TS("server_ts", R.string.dlna_source_server_ts),
        SERVER_FILE("server_file", R.string.attempt_server_file),
        MP4("mp4", R.string.attempt_mp4),
        SERVER_HLS("server_hls", R.string.attempt_server_hls),
        LOCAL_FILE("local_file", R.string.attempt_local_file),
        LOCAL_TS("local_ts", R.string.dlna_source_local_ts),
        LOCAL_HLS("local_hls", R.string.attempt_local_hls),
    }

    private fun attemptLabel(kind: DlnaAttemptKind): String = str(kind.labelRes)

    private data class DlnaAttempt(
        val kind: DlnaAttemptKind,
        val url: String? = null,
        val mime: String? = null,
        val seekable: Boolean = false,
        val verify: Boolean = false,
    )

    private suspend fun startFileProxy(
        url: String,
        mimeType: String,
        deviceName: String,
    ): Pair<String, String>? {
        CastProxyService.start(getApplication(), deviceName)
        return try {
            val dlnaMime = if (
                mimeType.contains("mp2t", ignoreCase = true) ||
                mimeType.contains("mpeg", ignoreCase = true)
            ) {
                "video/mpeg"
            } else {
                mimeType
            }
            val session = container.hlsProxy.startFile(url, dlnaMime)
            session.masterUrl to dlnaMime
        } catch (error: Exception) {
            HttpClients.logFailure("LocalFileProxy", error)
            CastProxyService.stop(getApplication())
            null
        }
    }

    private fun startDlnaMonitor(
        device: TvDevice,
        stream: StreamInfo,
        startSeconds: Int,
    ) {
        stopDlnaMonitor()
        monitorStartSeconds = startSeconds
        monitorLastPositionMs = startSeconds * 1000L
        val proxy = container.hlsProxy.status.value
        monitorProxySessionId = if (proxy.running) proxy.sessionId else null
        monitorStartedAt = System.currentTimeMillis()
        DiagnosticsLog.add(
            "monitor start device=${device.name} start=${startSeconds}s " +
                "proxy=${monitorProxySessionId ?: "-"}",
        )
        dlnaMonitorJob = viewModelScope.launch {
            var stoppedCount = 0
            var errorCount = 0
            var lastState: String? = null
            var lastLogAt = 0L
            while (isActive) {
                delay(2_500)
                val now = System.currentTimeMillis()
                val proxyNow = container.hlsProxy.status.value
                if (monitorProxySessionId != null &&
                    proxyNow.sessionId == monitorProxySessionId &&
                    proxyNow.lastEndReason != null &&
                    proxyNow.lastEndAt > monitorStartedAt &&
                    proxyNow.lastEndReason !in NORMAL_PROXY_END_REASONS
                ) {
                    DiagnosticsLog.add(
                        "monitor proxy ended reason=${proxyNow.lastEndReason} " +
                            "bytes=${proxyNow.bytesSent}",
                    )
                    handleDlnaLoss(
                        device = device,
                        stream = stream,
                        positionMs = monitorLastPositionMs,
                        reason = "proxy:${proxyNow.lastEndReason}",
                    )
                    return@launch
                }

                val status = runCatching {
                    container.dlna.playbackStatus(device)
                }.getOrNull()
                if (status == null) {
                    errorCount += 1
                    DiagnosticsLog.add("monitor no status ($errorCount/3)")
                    if (errorCount >= 3) {
                        handleDlnaLoss(
                            device = device,
                            stream = stream,
                            positionMs = monitorLastPositionMs,
                            reason = "sin respuesta de la TV",
                        )
                        return@launch
                    }
                    continue
                }
                errorCount = 0
                val state = status.state
                if (state == "STOPPED" || state == "NO_MEDIA_PRESENT") {
                    val duration = status.durationMs
                    val reachedEnd = duration != null &&
                        duration > 0 &&
                        monitorLastPositionMs >= duration - 5_000L
                    if (reachedEnd) {
                        DiagnosticsLog.add(
                            "monitor reached end position=$monitorLastPositionMs " +
                                "duration=$duration",
                        )
                        _ui.update {
                            it.copy(
                                remotePlaybackDevice = null,
                                remoteDeviceId = null,
                                tvAction = TvAction.Idle,
                            )
                        }
                        return@launch
                    }
                    stoppedCount += 1
                    if (stoppedCount >= 2) {
                        handleDlnaLoss(
                            device = device,
                            stream = stream,
                            positionMs = monitorLastPositionMs,
                            reason = "estado $state",
                        )
                        return@launch
                    }
                } else {
                    stoppedCount = 0
                    val position = status.positionMs
                    if (position != null) {
                        val absolute = monitorStartSeconds * 1000L +
                            position.coerceAtLeast(0)
                        if (absolute > monitorLastPositionMs) {
                            monitorLastPositionMs = absolute
                        }
                    }
                }
                if (state != lastState || now - lastLogAt >= 10_000) {
                    DiagnosticsLog.add(
                        "monitor state=$state pos=${status.positionMs} " +
                            "duration=${status.durationMs} last=${monitorLastPositionMs}",
                    )
                    lastState = state
                    lastLogAt = now
                }
            }
        }
    }

    private fun stopDlnaMonitor() {
        dlnaMonitorJob?.cancel()
        dlnaMonitorJob = null
        monitorProxySessionId = null
        monitorLastPositionMs = 0L
        monitorStartedAt = 0L
    }

    private fun handleDlnaLoss(
        device: TvDevice,
        stream: StreamInfo,
        positionMs: Long,
        reason: String,
    ) {
        val safePosition = positionMs.coerceAtLeast(0L)
        DiagnosticsLog.add(
            "DLNA LOST device=${device.name} position=${safePosition}ms reason=$reason",
        )
        logNetworkSnapshot()
        prefs.savePosition(stream.progressKey, safePosition)
        stopLocalProxy("dlna-lost")
        _ui.update {
            it.copy(
                remotePlaybackDevice = null,
                remoteDeviceId = null,
                castAttempt = null,
                castPrompt = null,
                tvAction = TvAction.Failure(
                    device.id,
                    str(R.string.repro_lost_title) + " " + formatPosition(safePosition) + ".",
                ),
                dlnaLost = DlnaLostUi(
                    device = device,
                    stream = stream,
                    positionMs = safePosition,
                    reason = reason,
                ),
            )
        }
        viewModelScope.launch {
            runCatching { container.dlna.stop(device) }
        }
        stopDlnaMonitor()
    }

    @Suppress("DEPRECATION")
    private fun logNetworkSnapshot() {
        runCatching {
            val wifi = getApplication<Application>()
                .getSystemService(WifiManager::class.java)
            val info = wifi?.connectionInfo
            DiagnosticsLog.add(
                "network rssi=${info?.rssi ?: "-"} " +
                    "link=${info?.linkSpeed ?: "-"}Mbps " +
                    "freq=${info?.frequency ?: "-"}MHz " +
                    "ip=${LocalHlsProxy.defaultLocalIpv4() ?: "-"}",
            )
        }.onFailure {
            DiagnosticsLog.add("network info failed: ${it.message}")
        }
    }

    private fun formatPosition(positionMs: Long): String {
        val total = (positionMs / 1000).coerceAtLeast(0)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    private fun markDlnaSuccess(device: TvDevice, result: DlnaResult) {
        _ui.update {
            it.copy(
                tvAction = TvAction.Success(
                    device.id,
                    if (result.playing) {
str(R.string.dlna_playing, device.name)
                    } else {
str(R.string.dlna_sent, device.name)
                    },
                ),
                remotePlaybackDevice = device.name,
                remoteDeviceId = device.id,
                castAttempt = null,
                castPrompt = null,
            )
        }
    }

    private fun failDlna(device: TvDevice, message: String) {
        _ui.update {
            it.copy(
                tvAction = TvAction.Failure(device.id, message),
                fallback = TvFallback(
                    deviceId = device.id,
                    deviceName = device.name,
                    message = message,
                    canOpenBrowser = device.supportsBrowser,
                    canPlayDlna = false,
                ),
                castAttempt = null,
                castPrompt = null,
            )
        }
    }

    private fun stopLocalProxy(reason: String = "app") {
        container.hlsProxy.stop(reason)
        CastProxyService.stop(getApplication())
    }

    override fun onCleared() {
        castDecision?.complete(CastDecision.CANCEL)
        castDecision = null
        castJob?.cancel()
        castJob = null
        stopDlnaMonitor()
        castProxyJob?.cancel()
        stopCastLocalProxy()
        stopLocalProxy("viewmodel-cleared")
        super.onCleared()
    }

    private suspend fun openSamsungNow(device: TvDevice, stream: StreamInfo) {
        val url = browserUrl(stream)
        if (url == null) {
            failAction(
                device,
                str(R.string.no_browser_url),
                canBrowser = false,
                canDlna = device.supportsDlna,
            )
            return
        }
        _ui.update {
            it.copy(
                tvAction = TvAction.Busy(
                    device.id,
str(R.string.connecting_samsung, device.name),
                ),
                fallback = null,
            )
        }
        val result = container.samsung.openBrowser(device.host, url)
        result.onSuccess {
            _ui.update {
                it.copy(
                    tvAction = TvAction.Success(
                        device.id,
str(R.string.samsung_browser_hint),
                    ),
                    remotePlaybackDevice = device.name,
                    remoteDeviceId = device.id,
                )
            }
        }.onFailure { error ->
            val message = error.message ?: str(R.string.browser_open_failed)
            _ui.update {
                it.copy(
                    tvAction = TvAction.Failure(device.id, message),
                    fallback = TvFallback(
                        deviceId = device.id,
                        deviceName = device.name,
                        message = message,
                        canOpenBrowser = false,
                        canPlayDlna = device.supportsDlna,
                    ),
                )
            }
        }
    }

    private suspend fun openLgNow(device: TvDevice, stream: StreamInfo) {
        val browser = browserUrl(stream)
        val hls = stream.directHlsUrl
        if (hls == null && browser == null) {
            failAction(
                device,
str(R.string.no_video_or_page),
                canBrowser = false,
                canDlna = device.supportsDlna,
            )
            return
        }
        _ui.update {
            it.copy(
                tvAction = TvAction.Busy(
                    device.id,
str(R.string.connecting_lg, device.name),
                ),
                fallback = null,
            )
        }
        val result = container.lg.open(
            host = device.host,
            hlsUrl = hls,
            tvUrl = browser,
            title = stream.title,
            description = stream.description,
        )
        result.onSuccess { outcome ->
            val message = when (outcome.action) {
                ar.wss.castea.cast.LgAction.MEDIA -> "Reproduciendo en ${device.name}"
                ar.wss.castea.cast.LgAction.BROWSER ->
str(R.string.lg_browser_opened)
            }
            _ui.update {
                it.copy(
                    tvAction = TvAction.Success(device.id, message),
                    remotePlaybackDevice = device.name,
                    remoteDeviceId = device.id,
                )
            }
        }.onFailure { error ->
            val message = error.message ?: str(R.string.lg_send_failed)
            _ui.update {
                it.copy(
                    tvAction = TvAction.Failure(device.id, message),
                    fallback = TvFallback(
                        deviceId = device.id,
                        deviceName = device.name,
                        message = message,
                        canOpenBrowser = false,
                        canPlayDlna = device.supportsDlna,
                    ),
                )
            }
        }
    }

    private fun openOnDlna(device: TvDevice) {
        if (ui.value.tvAction is TvAction.Busy) return
        playOnDlna(device)
    }

    private fun failAction(
        device: TvDevice,
        message: String,
        canBrowser: Boolean = device.supportsBrowser,
        canDlna: Boolean = device.supportsDlna,
    ) {
        _ui.update {
            it.copy(
                tvAction = TvAction.Failure(device.id, message),
                fallback = TvFallback(
                    deviceId = device.id,
                    deviceName = device.name,
                    message = message,
                    canOpenBrowser = canBrowser,
                    canPlayDlna = canDlna,
                ),
            )
        }
    }

    private fun browserUrl(stream: StreamInfo): String? {
        stream.tvUrl?.let { return it }
        stream.pageUrl?.let { return it }
        if (ui.value.screen is Screen.Browser) {
            ui.value.browserPageUrl?.takeIf {
                it.startsWith("http://", true) || it.startsWith("https://", true)
            }?.let { return it }
        }
        val source = stream.sourceInput
        return source.takeIf {
            (it.startsWith("http://") || it.startsWith("https://")) &&
                it != stream.playbackUrl &&
                !isMediaPath(it)
        }
    }

    private fun normalizeBrowserUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isBlank()) return null
        LinkExtractor.extract(value)?.let { return it }
        if (value.startsWith("http://", true) || value.startsWith("https://", true)) return value
        if (value.contains("://") || value.any { it.isWhitespace() }) return null
        return "https://$value"
    }

    private fun isMediaPath(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        return listOf(
            ".m3u8", ".mpd", ".mp4", ".m4v", ".ts",
            ".mts", ".m2ts", ".webm", ".mkv", ".mov",
        ).any { path.endsWith(it) }
    }

    private fun findDevice(id: String): TvDevice? =
        ui.value.discovery.devices.firstOrNull { it.id == id }

    private val deviceComparator = compareByDescending<TvDevice> { it.supportsDlna }
        .thenByDescending { it.supportsSamsung || it.supportsLg }
        .thenBy { it.name.lowercase() }
}
