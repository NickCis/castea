package ar.wss.castea.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ar.wss.castea.R
import ar.wss.castea.model.TvProtocol
import kotlinx.coroutines.launch

@Composable
fun ManualTvDialog(
    onDismiss: () -> Unit,
    onAdd: suspend (String, TvProtocol) -> Result<Unit>,
) {
    var host by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(TvProtocol.AUTO) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun add() {
        if (busy || host.isBlank()) return
        busy = true
        error = null
        scope.launch {
            val result = onAdd(host.trim(), protocol)
            busy = false
            result.onSuccess { onDismiss() }
                .onFailure { error = it.message ?: "No se pudo agregar la TV." }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Rounded.Tv, contentDescription = null) },
        title = { Text(stringResource(R.string.add_tv_by_ip)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.add_tv_help),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = {
                        host = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.ip_hint)) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = protocol == TvProtocol.AUTO,
                        onClick = { protocol = TvProtocol.AUTO },
                        label = { Text(stringResource(R.string.auto)) },
                        enabled = !busy,
                    )
                    FilterChip(
                        selected = protocol == TvProtocol.SAMSUNG,
                        onClick = { protocol = TvProtocol.SAMSUNG },
                        label = { Text("Samsung") },
                        enabled = !busy,
                    )
                    FilterChip(
                        selected = protocol == TvProtocol.LG,
                        onClick = { protocol = TvProtocol.LG },
                        label = { Text("LG") },
                        enabled = !busy,
                    )
                }
                if (busy) {
                    Spacer(Modifier.height(2.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = stringResource(R.string.connecting),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                error?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = ::add, enabled = !busy && host.isNotBlank()) {
                Text(stringResource(R.string.add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.cancel))
            }
        },
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}
