package ar.wss.castea.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import ar.wss.castea.R
import ar.wss.castea.cast.CastManager
import ar.wss.castea.cast.CastUiState
import ar.wss.castea.model.StreamInfo
import ar.wss.castea.model.DlnaSource
import ar.wss.castea.model.TvDevice
import ar.wss.castea.resolve.LinkExtractor
import ar.wss.castea.resolve.MediaKind
import ar.wss.castea.resolve.MediaRequestDetector
import ar.wss.castea.ui.MainViewModel
import ar.wss.castea.ui.TvAction
import ar.wss.castea.ui.UiState
import ar.wss.castea.ui.theme.Ink

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    initialUrl: String?,
    ui: UiState,
    castState: CastUiState,
    viewModel: MainViewModel,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val handler = remember { Handler(Looper.getMainLooper()) }

    var address by rememberSaveable { mutableStateOf(initialUrl.orEmpty()) }
    var loading by remember { mutableStateOf(!initialUrl.isNullOrBlank()) }
    var progress by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var showStart by remember { mutableStateOf(initialUrl.isNullOrBlank()) }
    var showDevices by remember { mutableStateOf(false) }
    var manifestSeen by remember { mutableStateOf(false) }
    var bannerDismissed by remember { mutableStateOf(false) }
    var tsRunnable by remember { mutableStateOf<Runnable?>(null) }

    fun cancelTs() {
        tsRunnable?.let(handler::removeCallbacks)
        tsRunnable = null
    }

    fun showMedia(kind: MediaKind, url: String) {
        if (bannerDismissed) return
        if (MediaRequestDetector.isLikelySubtitle(url)) return
        if (MediaRequestDetector.isManifest(kind)) {
            manifestSeen = true
            cancelTs()
            viewModel.onBrowserMediaDetected(url, kind)
            return
        }
        if (kind == MediaKind.TS) {
            // HLS players request many .ts segments. If a manifest was seen,
            // ignore them. If no manifest appears, surface one after a short
            // delay so a direct MPEG-TS page can still be cast.
            if (manifestSeen || tsRunnable != null) return
            val runnable = Runnable {
                tsRunnable = null
                if (!manifestSeen && !bannerDismissed) {
                    viewModel.onBrowserMediaDetected(url, kind)
                }
            }
            tsRunnable = runnable
            handler.postDelayed(runnable, 1_200)
            return
        }
        // Progressive files (MP4 and friends) are safe to offer immediately.
        if (!manifestSeen) viewModel.onBrowserMediaDetected(url, kind)
    }

    val onMediaDetected = rememberUpdatedState<(MediaKind, String) -> Unit>(
        { kind, url -> showMedia(kind, url) },
    )
    val pageStartedCallback = rememberUpdatedState<(String) -> Unit> { url ->
        cancelTs()
        manifestSeen = false
        bannerDismissed = false
        showDevices = false
        loading = true
        progress = 0
        pageError = null
        if (url == "about:blank") {
            address = ""
            loading = false
            showStart = true
            viewModel.clearBrowserMedia()
            return@rememberUpdatedState
        }
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
            address = url
            showStart = false
            viewModel.onBrowserPageStarted(url)
        }
    }
    val pageFinishedCallback = rememberUpdatedState<(String) -> Unit> { url ->
        loading = false
        progress = 100
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
            address = url
            viewModel.onBrowserPageChanged(url)
        }
    }
    val pageChangedCallback = rememberUpdatedState<(String) -> Unit> { url ->
        if (!loading && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
            address = url
            viewModel.onBrowserPageChanged(url)
        }
    }

    val webView = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadsImagesAutomatically = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = false
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                safeBrowsingEnabled = true
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean = openExternal(context, request.url)

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    val url = request.url.toString()
                    val kind = MediaRequestDetector.detect(url) ?: return null
                    handler.post { onMediaDetected.value(kind, url) }
                    return null
                }

                override fun onPageStarted(
                    view: WebView,
                    url: String?,
                    favicon: Bitmap?,
                ) {
                    super.onPageStarted(view, url, favicon)
                    url?.let { pageStartedCallback.value(it) }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    url?.let { pageFinishedCallback.value(it) }
                }

                override fun doUpdateVisitedHistory(
                    view: WebView,
                    url: String?,
                    isReload: Boolean,
                ) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    url?.let { pageChangedCallback.value(it) }
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    super.onReceivedError(view, request, error)
                    if (request.isForMainFrame &&
                        (view.url == null || view.url == request.url.toString())
                    ) {
                        pageError = error.description?.toString()
                            ?.takeIf { it.isNotBlank() }
                            ?: context.getString(R.string.page_load_failed)
                        loading = false
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    if (view.url == null || view.url == "about:blank") {
                        progress = 100
                        loading = false
                        return
                    }
                    progress = newProgress
                    loading = newProgress < 100
                }

                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message,
                ): Boolean {
                    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                    val popup = WebView(view.context)
                    popup.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            popupView: WebView,
                            request: WebResourceRequest,
                        ): Boolean {
                            view.loadUrl(request.url.toString())
                            popupView.destroy()
                            return true
                        }
                    }
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }
            }
            post { loadUrl(initialUrl ?: "about:blank") }
        }
    }

    fun navigate() {
        val target = normalizeBrowserUrl(address) ?: return
        address = target
        pageError = null
        showStart = false
        webView.loadUrl(target)
        keyboard?.hide()
    }

    LaunchedEffect(Unit) {
        CastManager.init(context)
        if (initialUrl.isNullOrBlank()) {
            focusRequester.requestFocus()
        }
    }

    LaunchedEffect(initialUrl) {
        val target = initialUrl?.trim().orEmpty()
        if (target.isBlank()) {
            if (address.isNotBlank()) {
                address = ""
                pageError = null
                showStart = true
                webView.loadUrl("about:blank")
            }
            return@LaunchedEffect
        }
        if (address != target) {
            address = target
            pageError = null
            showStart = false
            webView.loadUrl(target)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            cancelTs()
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        }
    }

    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> webView.onResume()
                Lifecycle.Event.ON_PAUSE -> webView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler {
        if (webView.canGoBack()) webView.goBack() else onClose()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Ink)
            .safeDrawingPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    if (webView.canGoBack()) webView.goBack() else onClose()
                },
            ) {
                Icon(
                    Icons.Rounded.ArrowBack,
                    contentDescription = if (webView.canGoBack()) stringResource(R.string.nav_back) else stringResource(R.string.close_browser),
                )
            }
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                placeholder = { Text(stringResource(R.string.browser_hint)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { navigate() }),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
            )
            IconButton(
                onClick = {
                    if (loading) {
                        webView.stopLoading()
                        loading = false
                    } else {
                        if (address.isBlank()) {
                            focusRequester.requestFocus()
                        } else {
                            navigate()
                        }
                    }
                },
            ) {
                Icon(
                    if (loading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                    contentDescription = if (loading) stringResource(R.string.stop_loading) else stringResource(R.string.reload),
                )
            }
        }

        if (loading) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { webView },
                modifier = Modifier.fillMaxSize(),
            )

            if (showStart) {
                BrowserStartHint()
            }

            pageError?.let { error ->
                BrowserPageError(
                    message = error,
                    onRetry = {
                        pageError = null
                        webView.reload()
                    },
                    onEdit = {
                        pageError = null
                        focusRequester.requestFocus()
                    },
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BrowserTvStatus(ui.tvAction)
                ui.browserMedia?.takeIf { !bannerDismissed }?.let { detected ->
                    DetectedMediaCard(
                        stream = detected,
                        onSend = {
                            viewModel.prepareCast(detected)
                            showDevices = true
                        },
                        onDismiss = {
                            bannerDismissed = true
                            viewModel.clearBrowserMedia()
                        },
                    )
                }
            }
        }
    }

    if (showDevices && ui.browserMedia != null) {
        DeviceSheet(
            devices = ui.discovery.devices,
            loading = ui.discovery.loading,
            error = ui.discovery.error,
            action = ui.tvAction,
            castState = castState,
            onDismiss = {
                showDevices = false
                viewModel.prepareCast(null)
            },
            onRefresh = viewModel::refreshDevices,
            onSelect = viewModel::castTo,
            onOpenBrowser = { device: TvDevice ->
                when {
                    device.supportsSamsung -> viewModel.openOnSamsung(device)
                    device.supportsLg -> viewModel.openOnLg(device)
                }
            },
            onPlayDlna = { device, mode, source, start ->
                viewModel.playOnDlna(device, mode, source, start)
            },
            onRemoveManual = { viewModel.removeManualTv(it.host) },
            onAddManual = viewModel::addManualTv,
            onCastToggle = { CastManager.togglePlayPause() },
            onCastStop = { CastManager.stopCasting() },
            castLocalHlsProxy = ui.castLocalHlsProxy,
            onCastLocalHlsProxyChange = viewModel::setCastLocalHlsProxy,
            onCancelCast = viewModel::cancelCast,
            canStartFrom = ui.browserMedia?.hlsUrl != null,
            hasHls = ui.browserMedia?.hlsUrl != null,
            hasServerTs = ui.browserMedia?.let { stream ->
                stream.fileUrl != null &&
                    (stream.fileMimeType?.contains("mp2t", ignoreCase = true) == true ||
                        stream.fileMimeType?.contains("mpeg", ignoreCase = true) == true)
            } == true,
            hasServerFile = ui.browserMedia?.let { stream ->
                val isTs = stream.fileMimeType?.let {
                    it.contains("mp2t", ignoreCase = true) ||
                        it.contains("mpeg", ignoreCase = true)
                } == true
                (!stream.fileUrl.isNullOrBlank() && !isTs) ||
                    !stream.mp4Url.isNullOrBlank()
            } == true,
            onClearPreferred = viewModel::clearPreferredDlnaMethod,
        )
    }
}

@Composable
private fun DetectedMediaCard(
    stream: StreamInfo,
    onSend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val kind = when {
        stream.hlsUrl != null -> "HLS"
        stream.dashUrl != null -> "DASH"
        stream.fileMimeType?.contains("mp2t", ignoreCase = true) == true -> "MPEG-TS"
        else -> stringResource(R.string.file_kind)
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(21.dp),
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.video_detected),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "$kind · ${displayBrowserSource(stream.playbackUrl)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.close),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Button(
                onClick = onSend,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Tv, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.send_to_tv))
            }
        }
    }
}

@Composable
private fun BrowserTvStatus(action: TvAction) {
    when (action) {
        TvAction.Idle -> Unit
        is TvAction.Busy -> Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = action.message,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }
        is TvAction.Success -> Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = action.message,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        is TvAction.Failure -> Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = action.message,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun BrowserStartHint() {
    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.94f),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Rounded.Language,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(45.dp),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.browser_start_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.browser_start_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.browser_limitations),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
    }
}

@Composable
private fun BrowserPageError(
    message: String,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.94f),
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.browser_error_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                TextButton(onClick = onEdit) { Text(stringResource(R.string.browser_edit_url)) }
            }
        }
    }
}

private fun normalizeBrowserUrl(raw: String): String? {
    val value = raw.trim()
    if (value.isBlank()) return null
    if (value.startsWith("http://", true) || value.startsWith("https://", true)) return value
    if (value.contains("://") || value.any { it.isWhitespace() }) return null
    return "https://$value"
}

private fun openExternal(context: Context, uri: Uri): Boolean {
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme == "http" || scheme == "https" || scheme == "about" ||
        scheme == "data" || scheme == "blob"
    ) {
        return false
    }
    return runCatching {
        val intent = if (scheme == "intent") {
            Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
        } else {
            Intent(Intent.ACTION_VIEW, uri)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(true)
}

private fun displayBrowserSource(url: String): String {
    val origin = LinkExtractor.origin(url)
    val host = origin?.removePrefix("https://")?.removePrefix("http://")
    return host?.takeIf { it.isNotBlank() } ?: url
}
