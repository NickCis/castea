package ar.wss.castea

import android.content.Context
import ar.wss.castea.cast.DlnaController
import ar.wss.castea.cast.LgWebOsClient
import ar.wss.castea.cast.LocalHlsProxy
import ar.wss.castea.cast.SamsungTvClient
import ar.wss.castea.cast.TvDiscovery
import ar.wss.castea.core.AppPreferences
import ar.wss.castea.core.HttpClients
import ar.wss.castea.resolve.StreamResolver

class AppContainer(context: Context) {
    val prefs = AppPreferences(context)
    val resolver = StreamResolver(http = HttpClients.remote)
    val discovery = TvDiscovery(context, HttpClients.local, prefs)
    val dlna = DlnaController(HttpClients.local)
    val hlsProxy = LocalHlsProxy(HttpClients.streaming)
    val samsung = SamsungTvClient(HttpClients.local, prefs)
    val lg = LgWebOsClient(HttpClients.local, prefs)
}
