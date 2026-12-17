package ar.wss.castea.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.mediarouter.app.MediaRouteButton
import ar.wss.castea.R
import ar.wss.castea.cast.CastManager
import ar.wss.castea.cast.CastUiState
import ar.wss.castea.model.TvDevice
import ar.wss.castea.model.DlnaCastMode
import ar.wss.castea.model.DlnaSource
import ar.wss.castea.model.TvProtocol
import ar.wss.castea.ui.TvAction
import ar.wss.castea.ui.components.CastRouteButton
import ar.wss.castea.ui.components.ManualTvDialog
import ar.wss.castea.ui.theme.Rose

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceSheet(
    devices: List<TvDevice>,
    loading: Boolean,
    error: String?,
    action: TvAction,
    castState: CastUiState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onSelect: (TvDevice) -> Unit,
    onOpenBrowser: (TvDevice) -> Unit,
    onPlayDlna: (TvDevice, DlnaCastMode, DlnaSource, Int?) -> Unit,
    onRemoveManual: (TvDevice) -> Unit,
    onAddManual: suspend (String, TvProtocol) -> Result<Unit>,
    onCastToggle: () -> Unit,
    onCastStop: () -> Unit,
    showCastNotificationHint: Boolean = false,
    onRequestCastNotificationPermission: () -> Unit = {},
    castLocalHlsProxy: Boolean = false,
    onCastLocalHlsProxyChange: (Boolean) -> Unit = {},
    playbackPositionMs: Long = 0L,
    canStartFrom: Boolean = false,
    hasHls: Boolean = false,
    hasServerTs: Boolean = false,
    hasServerFile: Boolean = false,
    remoteDeviceId: String? = null,
    onStopDlna: () -> Unit = {},
    onCancelCast: () -> Unit = {},
    onClearPreferred: (TvDevice) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    var showManualDialog by remember { mutableStateOf(false) }
    var routeButton by remember { mutableStateOf<MediaRouteButton?>(null) }

    LaunchedEffect(Unit) {
        CastManager.init(context)
        onRefresh()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.choose_tv),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = stringResource(R.string.device_sheet_subtitle),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onRefresh, enabled = !loading) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.refresh),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            CastRow(
                castState = castState,
                hasHls = hasHls,
                localHlsProxy = castLocalHlsProxy,
                onToggleLocalHlsProxy = {
                    onCastLocalHlsProxyChange(!castLocalHlsProxy)
                },
                onOpenChooser = { routeButton?.performClick() },
                onCreated = { routeButton = it },
                onToggle = onCastToggle,
                onStop = onCastStop,
            )

            if (action is TvAction.Busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = action.message,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancelCast) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }

            if (showCastNotificationHint) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.cast_notification_banner_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = stringResource(R.string.cast_notification_banner_text),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = onRequestCastNotificationPermission) {
                            Text(stringResource(R.string.cast_notification_allow))
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Devices,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(19.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.discovered_tvs),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.weight(1f))
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(17.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }

            if (loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.searching_tvs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            error?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (devices.isEmpty() && !loading) {
                Text(
                    text = stringResource(R.string.no_tvs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            devices.forEach { device ->
                DeviceRow(
                    device = device,
                    action = action,
                    isRemoteActive = remoteDeviceId == device.id,
                    canStartFrom = canStartFrom,
                    hasHls = hasHls,
                    hasServerTs = hasServerTs,
                    hasServerFile = hasServerFile,
                    startPositionMs = playbackPositionMs,
                    onClick = { onSelect(device) },
                    onOpenBrowser = { onOpenBrowser(device) },
                    onPlayDlna = { mode, source, start ->
                        onPlayDlna(device, mode, source, start)
                    },
                    onStopDlna = onStopDlna,
                    onClearPreferred = { onClearPreferred(device) },
                    onRemove = { onRemoveManual(device) },
                )
            }

            Spacer(Modifier.height(2.dp))
            OutlinedButton(
                onClick = { showManualDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.add_tv_by_ip))
            }

            Text(
                text = stringResource(R.string.no_tv_tip),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showManualDialog) {
        ManualTvDialog(
            onDismiss = { showManualDialog = false },
            onAdd = onAddManual,
        )
    }
}

@Composable
private fun CastRow(
    castState: CastUiState,
    hasHls: Boolean,
    localHlsProxy: Boolean,
    onToggleLocalHlsProxy: () -> Unit,
    onOpenChooser: () -> Unit,
    onCreated: (MediaRouteButton) -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = castState.available, onClick = onOpenChooser),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = Rose.copy(alpha = 0.14f),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Cast,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.cast),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = when {
                            !castState.available -> stringResource(R.string.cast_unavailable)
                            castState.connected -> castState.deviceName ?: stringResource(R.string.connected)
                            castState.hasDevices -> stringResource(R.string.cast_devices_found)
                            else -> stringResource(R.string.cast_tap_icon)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!castState.available) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (castState.available) {
                    CastRouteButton(onCreated = onCreated)
                }
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(
                            Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.cast_options),
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                    ) {
                        DropdownMenuItem(
                            enabled = hasHls,
                            text = {
                                Column {
                                    Text(
                                        text = stringResource(R.string.cast_local_hls_proxy),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = if (hasHls) {
                                            stringResource(R.string.cast_local_hls_proxy_desc)
                                        } else {
                                            stringResource(R.string.cast_local_hls_proxy_no_hls)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            leadingIcon = {
                                Checkbox(
                                    checked = localHlsProxy,
                                    onCheckedChange = null,
                                    enabled = hasHls,
                                )
                            },
                            onClick = {
                                onToggleLocalHlsProxy()
                                showMenu = false
                            },
                        )
                    }
                }
            }

            if (castState.connected) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (castState.isPlaying) stringResource(R.string.playing) else stringResource(R.string.paused),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
                        Icon(
                            if (castState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                        )
                    }
                    IconButton(onClick = onStop, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Rounded.Stop,
                            contentDescription = stringResource(R.string.cast_stop),
                        )
                    }
                }
            }

            if (castState.error != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = castState.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (!castState.available && castState.unavailableReason != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = castState.unavailableReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DeviceRow(
    device: TvDevice,
    action: TvAction,
    canStartFrom: Boolean,
    hasHls: Boolean,
    hasServerTs: Boolean,
    hasServerFile: Boolean,
    startPositionMs: Long,
    isRemoteActive: Boolean,
    onClick: () -> Unit,
    onOpenBrowser: () -> Unit,
    onPlayDlna: (DlnaCastMode, DlnaSource, Int?) -> Unit,
    onStopDlna: () -> Unit,
    onClearPreferred: () -> Unit,
    onRemove: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var showStartDialog by remember { mutableStateOf(false) }
    var showSourceDialog by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf(DlnaSource.AUTO) }
    var sourceMode by remember { mutableStateOf(DlnaCastMode.AUTO) }
    var startText by remember { mutableStateOf("") }
    val startSeconds = parseStartSeconds(startText)
    val activeAction = when (action) {
        is TvAction.Busy -> action.takeIf { it.deviceId == device.id }
        is TvAction.Success -> action.takeIf { it.deviceId == device.id }
        is TvAction.Failure -> action.takeIf { it.deviceId == device.id }
        TvAction.Idle -> null
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(start = 13.dp, end = 5.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = device.name,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (device.manual) {
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = stringResource(R.string.manual),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
                Text(
                    text = buildString {
                        append(device.subtitle)
                        if (!device.model.isNullOrBlank() && !device.name.contains(device.model)) {
                            append(" · ").append(device.model)
                        }
                        append(" · ").append(device.host)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                when (activeAction) {
                    is TvAction.Busy -> {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = activeAction.message,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    is TvAction.Success -> {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = activeAction.message,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    is TvAction.Failure -> {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = activeAction.message,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    else -> Unit
                }
            }

            when {
                activeAction is TvAction.Busy -> CircularProgressIndicator(
                    modifier = Modifier
                        .padding(horizontal = 12.dp)
                        .size(20.dp),
                    strokeWidth = 2.dp,
                )
                else -> Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            Icons.Rounded.MoreVert,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        if (device.supportsDlna) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dlna_auto)) },
                                leadingIcon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onPlayDlna(DlnaCastMode.AUTO, DlnaSource.AUTO, null)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dlna_force_proxy)) },
                                leadingIcon = { Icon(Icons.Rounded.Tv, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onPlayDlna(DlnaCastMode.PROXY, DlnaSource.AUTO, null)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dlna_direct_only)) },
                                leadingIcon = { Icon(Icons.Rounded.Cast, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    source = DlnaSource.AUTO
                                    sourceMode = DlnaCastMode.DIRECT
                                    showSourceDialog = true
                                },
                            )
                            if (canStartFrom) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.dlna_start_from)) },
                                    leadingIcon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        startText = formatStartPosition(startPositionMs)
                                        showStartDialog = true
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dlna_source_title)) },
                                leadingIcon = { Icon(Icons.Rounded.Cast, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    source = DlnaSource.AUTO
                                    sourceMode = DlnaCastMode.AUTO
                                    showSourceDialog = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.dlna_clear_preferred)) },
                                leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onClearPreferred()
                                },
                            )
                            if (isRemoteActive) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.dlna_stop)) },
                                    leadingIcon = { Icon(Icons.Rounded.Stop, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        onStopDlna()
                                    },
                                )
                            }
                        }
                        if (device.supportsBrowser) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.open_tv_browser)) },
                                leadingIcon = { Icon(Icons.Rounded.OpenInNew, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onOpenBrowser()
                                },
                            )
                        }
                        if (device.manual) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.remove_tv)) },
                                leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                                onClick = {
                                    menuOpen = false
                                    onRemove()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showStartDialog) {
        AlertDialog(
            onDismissRequest = { showStartDialog = false },
            title = { Text(stringResource(R.string.dlna_start_from_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.dlna_start_from_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = startText,
                        onValueChange = { startText = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.start_time_label)) },
                        isError = startText.isNotBlank() && startSeconds == null,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = startSeconds != null && startSeconds > 0,
                    onClick = {
                        startSeconds?.let { seconds ->
                            showStartDialog = false
                            onPlayDlna(DlnaCastMode.AUTO, DlnaSource.AUTO, seconds)
                        }
                    },
                ) {
                    Text(stringResource(R.string.dlna_start_from_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showStartDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showSourceDialog) {
        AlertDialog(
            onDismissRequest = { showSourceDialog = false },
            title = { Text(stringResource(R.string.dlna_source_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dlna_mode_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    SourceOption(
                        label = stringResource(R.string.dlna_mode_auto),
                        selected = sourceMode == DlnaCastMode.AUTO,
                        onClick = { sourceMode = DlnaCastMode.AUTO },
                    )
                    SourceOption(
                        label = stringResource(R.string.dlna_mode_direct),
                        selected = sourceMode == DlnaCastMode.DIRECT,
                        onClick = {
                            sourceMode = DlnaCastMode.DIRECT
                            if (source == DlnaSource.LOCAL_TS) {
                                source = DlnaSource.AUTO
                            }
                        },
                    )
                    SourceOption(
                        label = stringResource(R.string.dlna_mode_proxy),
                        selected = sourceMode == DlnaCastMode.PROXY,
                        onClick = { sourceMode = DlnaCastMode.PROXY },
                    )
                    if (sourceMode == DlnaCastMode.DIRECT) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.direct_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.dlna_source_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    SourceOption(
                        label = stringResource(R.string.dlna_source_auto),
                        selected = source == DlnaSource.AUTO,
                        onClick = { source = DlnaSource.AUTO },
                    )
                    if (hasHls) {
                        SourceOption(
                            label = stringResource(R.string.dlna_source_hls),
                            selected = source == DlnaSource.HLS,
                            onClick = { source = DlnaSource.HLS },
                        )
                        if (sourceMode != DlnaCastMode.DIRECT) {
                            SourceOption(
                                label = stringResource(R.string.dlna_source_local_ts),
                                selected = source == DlnaSource.LOCAL_TS,
                                onClick = { source = DlnaSource.LOCAL_TS },
                            )
                        }
                    }
                    if (hasServerTs) {
                        SourceOption(
                            label = stringResource(R.string.dlna_source_server_ts),
                            selected = source == DlnaSource.SERVER_TS,
                            onClick = { source = DlnaSource.SERVER_TS },
                        )
                    }
                    if (hasServerFile) {
                        SourceOption(
                            label = stringResource(R.string.dlna_source_file),
                            selected = source == DlnaSource.FILE,
                            onClick = { source = DlnaSource.FILE },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSourceDialog = false
                        onPlayDlna(sourceMode, source, null)
                    },
                ) {
                    Text(stringResource(R.string.dlna_source_send))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSourceDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun SourceOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

private fun parseStartSeconds(value: String): Int? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val parts = trimmed.split(':')
    return when (parts.size) {
        1 -> parts[0].toIntOrNull()?.times(60)
        2 -> {
            val minutes = parts[0].toIntOrNull() ?: return null
            val seconds = parts[1].toIntOrNull() ?: return null
            if (seconds !in 0..59) null else minutes * 60 + seconds
        }
        3 -> {
            val hours = parts[0].toIntOrNull() ?: return null
            val minutes = parts[1].toIntOrNull() ?: return null
            val seconds = parts[2].toIntOrNull() ?: return null
            if (minutes !in 0..59 || seconds !in 0..59) {
                null
            } else {
                hours * 3600 + minutes * 60 + seconds
            }
        }
        else -> null
    }
}

private fun formatStartPosition(positionMs: Long): String {
    val totalSeconds = (positionMs / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
