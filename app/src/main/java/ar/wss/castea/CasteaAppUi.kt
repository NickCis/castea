package ar.wss.castea

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ar.wss.castea.core.shareDiagnostics
import ar.wss.castea.model.StreamInfo
import ar.wss.castea.ui.CastDecision
import ar.wss.castea.ui.MainViewModel
import ar.wss.castea.ui.Screen
import ar.wss.castea.ui.components.HelpSheet
import ar.wss.castea.ui.screens.BrowserScreen
import ar.wss.castea.ui.screens.FailureScreen
import ar.wss.castea.ui.screens.HomeScreen
import ar.wss.castea.ui.screens.PlayerScreen
import ar.wss.castea.ui.screens.ResolvingScreen

@Composable
fun CasteaAppUi(viewModel: MainViewModel) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val castState by viewModel.castState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showHelp by remember { mutableStateOf(false) }

    BackHandler(enabled = ui.screen !is Screen.Home && ui.screen !is Screen.Browser) {
        viewModel.goHome()
    }

    when (val screen = ui.screen) {
        Screen.Home -> HomeScreen(
            recents = ui.recents,
            onOpen = viewModel::open,
            onBrowse = { input -> viewModel.openBrowser(input) },
            onRemoveRecent = viewModel::removeRecent,
            onClearRecents = viewModel::clearRecents,
            onHelp = { showHelp = true },
        )

        is Screen.Resolving -> ResolvingScreen(
            input = screen.input,
            onCancel = viewModel::cancelResolution,
        )

        is Screen.Failure -> FailureScreen(
            input = screen.input,
            message = screen.message,
            hint = screen.hint,
            onRetry = viewModel::retry,
            onEdit = viewModel::goHome,
        )

        is Screen.Browser -> BrowserScreen(
            initialUrl = screen.initialUrl,
            ui = ui,
            castState = castState,
            viewModel = viewModel,
            onClose = viewModel::goHome,
        )

        is Screen.Player -> PlayerScreen(
            stream = screen.stream,
            ui = ui,
            castState = castState,
            viewModel = viewModel,
            onBack = viewModel::goHome,
            onShare = { shareStream(context, screen.stream) },
            onCopyLink = {
                clipboard.setText(AnnotatedString(screen.stream.shareUrl))
                Toast.makeText(
                    context,
                    context.getString(R.string.link_copied),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }

    ui.fallback?.let { fallback ->
        AlertDialog(
            onDismissRequest = viewModel::dismissFallback,
            title = {
                Text(stringResource(R.string.fallback_title))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = fallback.message,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = fallback.deviceName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = if (fallback.canOpenBrowser) {
                            stringResource(R.string.fallback_dlna_body)
                        } else {
                            stringResource(R.string.fallback_add_ip)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    if (fallback.canPlayDlna) {
                        TextButton(onClick = viewModel::retryFallbackDlna) {
                            Text(stringResource(R.string.try_dlna))
                        }
                    }
                    if (fallback.canOpenBrowser) {
                        TextButton(onClick = viewModel::fallbackOpenBrowser) {
                            Text(stringResource(R.string.fallback_browser))
                        }
                    }
                    TextButton(onClick = viewModel::dismissFallback) {
                        Text(stringResource(R.string.close))
                    }
                }
            },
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

    ui.dlnaLost?.let { lost ->
        val position = formatLostPosition(lost.positionMs)
        AlertDialog(
            onDismissRequest = viewModel::dismissDlnaLost,
            title = { Text(stringResource(R.string.repro_lost_title)) },
            text = {
                Text(
                    stringResource(R.string.repro_lost_text, lost.device.name, position),
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::resumeDlnaLost) {
                    Text(stringResource(R.string.resume_from, position))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissDlnaLost) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }

    ui.castPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = {
                viewModel.resolveCastPrompt(CastDecision.KEEP)
            },
            title = { Text(stringResource(R.string.cast_confirm_title)) },
            text = {
                Text(
                    stringResource(R.string.cast_confirm_text, prompt.label, prompt.deviceName),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.resolveCastPrompt(CastDecision.NEXT)
                    },
                ) {
                    Text(stringResource(R.string.try_next))
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            viewModel.resolveCastPrompt(CastDecision.KEEP)
                        },
                    ) {
                        Text(stringResource(R.string.leave_as_is))
                    }
                    TextButton(
                        onClick = {
                            viewModel.resolveCastPrompt(CastDecision.CANCEL)
                        },
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            },
        )
    }
}

private fun formatLostPosition(positionMs: Long): String {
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

private fun shareStream(context: Context, stream: StreamInfo) {
    val text = buildString {
        if (stream.title.isNotBlank()) append(stream.title).append('\n')
        append(stream.shareUrl)
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_link_chooser)))
}
