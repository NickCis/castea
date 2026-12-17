package ar.wss.castea.ui.screens

import android.content.res.Configuration
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import ar.wss.castea.R
import ar.wss.castea.cast.CastManager
import ar.wss.castea.cast.CastUiState
import ar.wss.castea.core.HttpClients
import ar.wss.castea.core.shareDiagnostics
import ar.wss.castea.model.StreamInfo
import ar.wss.castea.model.DlnaSource
import ar.wss.castea.model.TvDevice
import ar.wss.castea.model.TvProtocol
import ar.wss.castea.resolve.LinkExtractor
import ar.wss.castea.ui.MainViewModel
import ar.wss.castea.ui.CastAttemptUi
import ar.wss.castea.ui.PlaybackErrorText
import ar.wss.castea.ui.TvAction
import ar.wss.castea.ui.UiState
import ar.wss.castea.ui.components.CastRouteButton
import ar.wss.castea.ui.components.HelpSheet
import ar.wss.castea.ui.theme.Ink
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun PlayerScreen(
    stream: StreamInfo,
    ui: UiState,
    castState: CastUiState,
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onCopyLink: () -> Unit,
) {
    val context = LocalContext.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val lifecycleOwner = LocalLifecycleOwner.current
    val startPosition = remember(stream.progressKey) {
        viewModel.positionFor(stream.progressKey)
    }

    val exoPlayer = remember(stream.playbackUrl) {
        buildPlayer(context, stream, startPosition)
    }
    var playbackError by remember(stream.playbackUrl) { mutableStateOf<String?>(null) }
    var showDevices by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    var previewPositionMs by remember(stream.progressKey) {
        mutableStateOf(startPosition)
    }
    var notificationPermissionGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationPermissionGranted = granted }
    val httpsDirect = stream.fileUrl?.startsWith("https://", ignoreCase = true) == true ||
        stream.mp4Url?.startsWith("https://", ignoreCase = true) == true
    val hasAnyDirectFile = !stream.fileUrl.isNullOrBlank() ||
        !stream.mp4Url.isNullOrBlank()
    val hasServerTs = stream.fileUrl != null &&
        (stream.fileMimeType?.contains("mp2t", ignoreCase = true) == true ||
            stream.fileMimeType?.contains("mpeg", ignoreCase = true) == true)
    val hasServerFile = (!stream.fileUrl.isNullOrBlank() && !hasServerTs) ||
        !stream.mp4Url.isNullOrBlank()
    val usesLocalCastProxy =
        (ui.castLocalHlsProxy && stream.directHlsUrl != null) ||
            httpsDirect ||
            (stream.hlsUrl != null && !hasAnyDirectFile)

    LaunchedEffect(Unit) {
        CastManager.init(context)
    }

    LaunchedEffect(stream.castUrl) {
        viewModel.prepareCast(stream)
    }

    LaunchedEffect(ui.dlnaLost?.positionMs, ui.dlnaLost?.stream?.progressKey) {
        val lost = ui.dlnaLost ?: return@LaunchedEffect
        if (lost.stream.progressKey == stream.progressKey) {
            exoPlayer.seekTo(lost.positionMs)
            exoPlayer.pause()
        }
    }

    LaunchedEffect(exoPlayer) {
        var saveTick = 0
        while (isActive) {
            delay(1_000)
            previewPositionMs = exoPlayer.currentPosition
            saveTick += 1
            if (saveTick >= 5) {
                saveTick = 0
                if (exoPlayer.isPlaying) {
                    viewModel.savePosition(stream.progressKey, exoPlayer.currentPosition)
                }
            }
        }
    }

    LaunchedEffect(castState.connected, ui.remotePlaybackDevice) {
        if (castState.connected || ui.remotePlaybackDevice != null) {
            exoPlayer.pause()
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val duration = exoPlayer.duration
                    if (duration > 0 && exoPlayer.currentPosition > duration - 15_000) {
                        exoPlayer.seekTo(0)
                        viewModel.clearPosition(stream.progressKey)
                    }
                }
                if (playbackState == Player.STATE_ENDED) {
                    viewModel.clearPosition(stream.progressKey)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) {
                    viewModel.savePosition(stream.progressKey, exoPlayer.currentPosition)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                HttpClients.logFailure("Player", error)
                playbackError = PlaybackErrorText.describe(context, error)
            }
        }
        exoPlayer.addListener(listener)

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.savePosition(stream.progressKey, exoPlayer.currentPosition)
                exoPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            viewModel.savePosition(stream.progressKey, exoPlayer.currentPosition)
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    val videoContent: @Composable (Modifier) -> Unit = { modifier ->
        Box(
            modifier = modifier
                .background(Color.Black),
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = true
                        controllerShowTimeoutMs = 3_500
                        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        setShowSubtitleButton(true)
                        setShowNextButton(false)
                        setShowPreviousButton(false)
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        keepScreenOn = true
                        player = exoPlayer
                    }
                },
                update = { view -> view.player = exoPlayer },
                modifier = Modifier.fillMaxSize(),
            )

            val casting = castState.connected
            val remote = ui.remotePlaybackDevice
            if (casting || remote != null) {
                CastOverlay(
                    title = if (casting) {
                        castState.deviceName ?: stringResource(R.string.cast)
                    } else {
                        remote ?: stringResource(R.string.tv)
                    },
                    isPlaying = if (casting) castState.isPlaying else true,
                    isChromecast = casting,
                    onToggle = { CastManager.togglePlayPause() },
                    onStopCast = { CastManager.stopCasting() },
                    onBackToPhone = {
                        if (casting) {
                            CastManager.stopCasting()
                        } else {
                            viewModel.stopRemotePlayback()
                        }
                        exoPlayer.play()
                    },
                )
            }

            playbackError?.let { error ->
                if (!castState.connected && ui.remotePlaybackDevice == null) {
                    PlaybackErrorOverlay(
                        message = error,
                        onRetry = { viewModel.open(stream.sourceInput) },
                        onSendToTv = { showDevices = true },
                    )
                }
            }
        }
    }

    if (isLandscape) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            videoContent(Modifier.fillMaxSize())
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.82f), Color.Transparent),
                        ),
                    )
                    .safeDrawingPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                }
                Text(
                    text = stream.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { showDevices = true }) {
                    Icon(Icons.Rounded.Tv, contentDescription = stringResource(R.string.send_to_tv))
                }
                if (castState.available) {
                    CastRouteButton()
                }
                IconButton(onClick = onShare) {
                    Icon(Icons.Rounded.Share, contentDescription = stringResource(R.string.share))
                }
                IconButton(onClick = { showHelp = true }) {
                    Icon(Icons.Rounded.HelpOutline, contentDescription = stringResource(R.string.help))
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Ink)
                .safeDrawingPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                }
                Text(
                    text = stream.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { showHelp = true }) {
                    Icon(
                        Icons.Rounded.HelpOutline,
                        contentDescription = stringResource(R.string.help),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            videoContent(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    stream.posterUrl?.let { poster ->
                        AsyncImage(
                            model = poster,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(64.dp)
                                .height(92.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                        )
                        Spacer(Modifier.width(14.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stream.title,
                            style = MaterialTheme.typography.headlineSmall,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = displaySource(stream),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Pill(if (stream.hlsUrl != null) stringResource(R.string.hls) else stringResource(R.string.video))
                            if (stream.subtitles.isNotEmpty()) {
                                Pill(stringResource(R.string.subs, stream.subtitles.map { it.language.uppercase() }.distinct().joinToString("/")))
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { showDevices = true },
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp),
                    ) {
                        Icon(Icons.Rounded.Tv, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.send_to_tv))
                    }
                    if (castState.available) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        ) {
                            CastRouteButton()
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = onShare) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.share))
                    }
                    TextButton(onClick = onCopyLink) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.copy_link))
                    }
                }

                ActionStatus(
                    action = ui.tvAction,
                    attempt = ui.castAttempt,
                    onCancel = viewModel::cancelCast,
                )

                if (castState.connected) {
                    CastBar(
                        castState = castState,
                        onToggle = { CastManager.togglePlayPause() },
                        onStop = { CastManager.stopCasting() },
                    )
                }

                stream.description?.takeIf { it.isNotBlank() }?.let { description ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = stringResource(R.string.description),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.player_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
        }
    }

    if (showDevices) {
        DeviceSheet(
            devices = ui.discovery.devices,
            loading = ui.discovery.loading,
            error = ui.discovery.error,
            action = ui.tvAction,
            castState = castState,
            onDismiss = { showDevices = false },
            onRefresh = viewModel::refreshDevices,
            onSelect = viewModel::castTo,
            onOpenBrowser = { device ->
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
            showCastNotificationHint = usesLocalCastProxy &&
                (ui.castLocalHlsProxy || ui.discovery.devices.any { it.supportsDlna }) &&
                !notificationPermissionGranted,
            onRequestCastNotificationPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            castLocalHlsProxy = ui.castLocalHlsProxy,
            onCastLocalHlsProxyChange = viewModel::setCastLocalHlsProxy,
            playbackPositionMs = previewPositionMs,
            canStartFrom = stream.directHlsUrl != null,
            hasHls = stream.directHlsUrl != null,
            hasServerTs = hasServerTs,
            hasServerFile = hasServerFile,
            remoteDeviceId = ui.remoteDeviceId,
            onStopDlna = viewModel::stopRemotePlayback,
            onCancelCast = viewModel::cancelCast,
            onClearPreferred = viewModel::clearPreferredDlnaMethod,
        )
    }

    if (showHelp) {
        HelpSheet(
            onDismiss = { showHelp = false },
            onShareDiagnostics = {
                shareDiagnostics(context, viewModel.diagnosticsText())
            },
        )
    }
}

@Composable
private fun CastOverlay(
    title: String,
    isPlaying: Boolean,
    isChromecast: Boolean,
    onToggle: () -> Unit,
    onStopCast: () -> Unit,
    onBackToPhone: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.82f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = if (isChromecast) Icons.Rounded.Cast else Icons.Rounded.Tv,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(38.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (isChromecast) stringResource(R.string.cast) else stringResource(R.string.tv),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isPlaying) stringResource(R.string.playing) else stringResource(R.string.paused),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (isChromecast) {
                    OutlinedButton(onClick = onToggle) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isPlaying) stringResource(R.string.pause) else stringResource(R.string.resume))
                    }
                    OutlinedButton(onClick = onStopCast) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.stop))
                    }
                } else {
                    OutlinedButton(onClick = onBackToPhone) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.watch_on_phone))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isChromecast) {
                    stringResource(R.string.remote_playing_note)
                } else {
                    stringResource(R.string.remote_stop_note)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 28.dp),
            )
        }
    }
}

@Composable
private fun PlaybackErrorOverlay(
    message: String,
    onRetry: () -> Unit,
    onSendToTv: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.86f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp),
        ) {
            Icon(
                Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(30.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.playback_error),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                Button(onClick = onSendToTv) { Text(stringResource(R.string.send_to_tv)) }
            }
        }
    }
}

@Composable
private fun ActionStatus(
    action: TvAction,
    attempt: CastAttemptUi?,
    onCancel: () -> Unit,
) {
    when (action) {
        TvAction.Idle -> Unit
        is TvAction.Busy -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = attempt?.let {
                            stringResource(R.string.probing_attempt, it.index, it.total, it.label)
                        } ?: action.message,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancel) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        }
        is TvAction.Success -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
        is TvAction.Failure -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = action.message,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun CastBar(
    castState: CastUiState,
    onToggle: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Cast,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = castState.deviceName ?: stringResource(R.string.cast),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (castState.isPlaying) stringResource(R.string.playing) else stringResource(R.string.paused),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
                Icon(
                    if (castState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                )
            }
            IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.Stop, contentDescription = stringResource(R.string.cast_stop))
            }
        }
    }
}

@Composable
private fun Pill(text: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun displaySource(stream: StreamInfo): String {
    val origin = LinkExtractor.origin(stream.pageUrl ?: stream.shareUrl)
    val host = origin?.removePrefix("https://")?.removePrefix("http://")
    val kind = if (stream.hlsUrl != null) stringResource(R.string.hls) else stringResource(R.string.video)
    return if (host != null) "$host · $kind" else stringResource(R.string.hls)
}

private fun buildPlayer(
    context: android.content.Context,
    stream: StreamInfo,
    startPosition: Long,
): ExoPlayer {
    val dataSourceFactory = DefaultHttpDataSource.Factory()
        .setUserAgent(HttpClients.USER_AGENT)
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(25_000)

    val player = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .build()

    player.setAudioAttributes(
        AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setUsage(C.USAGE_MEDIA)
            .build(),
        true,
    )
    player.setHandleAudioBecomingNoisy(true)

    val subtitles = stream.subtitles
        .filter {
            it.mimeType == "text/vtt" ||
                it.mimeType == "application/ttml+xml" ||
                it.mimeType == "application/x-subrip"
        }
        .map { subtitle ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
                .setMimeType(subtitle.mimeType)
                .setLanguage(subtitle.language)
                .setLabel(subtitle.label ?: subtitle.language.uppercase())
                .setSelectionFlags(0)
                .build()
        }

    val itemBuilder = MediaItem.Builder()
        .setUri(stream.playbackUrl)
        .setMimeType(stream.playbackMimeType)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(stream.title)
                .build(),
        )
    if (subtitles.isNotEmpty()) {
        itemBuilder.setSubtitleConfigurations(subtitles)
    }

    player.setMediaItem(itemBuilder.build(), startPosition.coerceAtLeast(0))
    player.prepare()
    player.playWhenReady = true
    return player
}

