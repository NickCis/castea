package ar.wss.castea.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.mediarouter.app.MediaRouteButton
import ar.wss.castea.cast.CastManager

@Suppress("DEPRECATION")
@Composable
fun CastRouteButton(
    modifier: Modifier = Modifier,
    onCreated: (MediaRouteButton) -> Unit = {},
) {
    val context = LocalContext.current
    val selector = remember { CastManager.routeSelector() } ?: return

    AndroidView(
        factory = { ctx ->
            MediaRouteButton(ctx).apply {
                setRouteSelector(selector)
                setAlwaysVisible(true)
                contentDescription = ctx.getString(ar.wss.castea.R.string.cast)
                onCreated(this)
            }
        },
        modifier = modifier.size(48.dp),
    )
}
