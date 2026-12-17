package ar.wss.castea.core

import android.content.Context
import android.content.SharedPreferences
import ar.wss.castea.model.ManualTv
import ar.wss.castea.model.RecentLink
import ar.wss.castea.model.TvProtocol
import org.json.JSONArray
import org.json.JSONObject

class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("lanzar_prefs", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- recents

    fun recentLinks(): List<RecentLink> {
        val raw = prefs.getString(KEY_RECENTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val url = item.optString("url").takeIf { it.isNotBlank() } ?: continue
                    add(
                        RecentLink(
                            url = url,
                            title = item.optString("title").ifBlank { url },
                            openedAt = item.optLong("openedAt"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addRecent(link: RecentLink) {
        val next = buildList {
            add(link)
            addAll(recentLinks().filterNot { it.url == link.url })
        }.take(MAX_RECENTS)
        val array = JSONArray()
        next.forEach { item ->
            array.put(
                JSONObject()
                    .put("url", item.url)
                    .put("title", item.title)
                    .put("openedAt", item.openedAt),
            )
        }
        prefs.edit().putString(KEY_RECENTS, array.toString()).apply()
    }

    fun removeRecent(url: String) {
        val array = JSONArray()
        recentLinks().filterNot { it.url == url }.forEach { item ->
            array.put(
                JSONObject()
                    .put("url", item.url)
                    .put("title", item.title)
                    .put("openedAt", item.openedAt),
            )
        }
        prefs.edit().putString(KEY_RECENTS, array.toString()).apply()
    }

    fun clearRecents() {
        prefs.edit().remove(KEY_RECENTS).apply()
    }

    // ------------------------------------------------------------------ cast

    fun castLocalHlsProxy(): Boolean = prefs.getBoolean(KEY_CAST_LOCAL_HLS, false)

    fun setCastLocalHlsProxy(value: Boolean) {
        prefs.edit().putBoolean(KEY_CAST_LOCAL_HLS, value).apply()
    }

    fun preferredDlnaMethod(deviceKey: String): String? =
        prefs.getString("dlna_method_${key(deviceKey)}", null)?.takeIf { it.isNotBlank() }

    fun setPreferredDlnaMethod(deviceKey: String, method: String) {
        prefs.edit().putString("dlna_method_${key(deviceKey)}", method).apply()
    }

    fun clearPreferredDlnaMethod(deviceKey: String) {
        prefs.edit().remove("dlna_method_${key(deviceKey)}").apply()
    }

    // -------------------------------------------------------------- progress

    fun position(key: String): Long = prefs.getLong("position_$key", 0L)

    fun savePosition(key: String, positionMs: Long) {
        if (positionMs < 5_000L) return
        prefs.edit().putLong("position_$key", positionMs).apply()
    }

    fun clearPosition(key: String) {
        prefs.edit().remove("position_$key").apply()
    }

    // ------------------------------------------------------------------- TVs

    fun manualTvs(): List<ManualTv> {
        val raw = prefs.getString(KEY_MANUAL_TVS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val host = item.optString("host").takeIf { it.isNotBlank() } ?: continue
                    val protocol = runCatching {
                        TvProtocol.valueOf(item.optString("protocol", TvProtocol.AUTO.name))
                    }.getOrDefault(TvProtocol.AUTO)
                    add(
                        ManualTv(
                            host = host,
                            name = item.optString("name").takeIf { it.isNotBlank() },
                            protocol = protocol,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addManualTv(tv: ManualTv) {
        val next = listOf(tv) + manualTvs().filterNot { it.host == tv.host }
        persistManualTvs(next)
    }

    fun removeManualTv(host: String) {
        persistManualTvs(manualTvs().filterNot { it.host == host })
    }

    private fun persistManualTvs(items: List<ManualTv>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("host", item.host)
                    .put("name", item.name ?: "")
                    .put("protocol", item.protocol.name),
            )
        }
        prefs.edit().putString(KEY_MANUAL_TVS, array.toString()).apply()
    }

    // --------------------------------------------------------- pairing tokens

    fun samsungToken(host: String): String? =
        prefs.getString("samsung_token_${key(host)}", null)?.takeIf { it.isNotBlank() }

    fun saveSamsungToken(host: String, token: String) {
        prefs.edit().putString("samsung_token_${key(host)}", token).apply()
    }

    fun clearSamsungToken(host: String) {
        prefs.edit().remove("samsung_token_${key(host)}").apply()
    }

    fun lgClientKey(host: String): String? =
        prefs.getString("lg_key_${key(host)}", null)?.takeIf { it.isNotBlank() }

    fun saveLgClientKey(host: String, key: String) {
        prefs.edit().putString("lg_key_${key(host)}", key).apply()
    }

    fun clearLgClientKey(host: String) {
        prefs.edit().remove("lg_key_${key(host)}").apply()
    }

    private fun key(host: String): String = host.replace(':', '_').replace('.', '_')

    companion object {
        private const val KEY_RECENTS = "recents"
        private const val KEY_MANUAL_TVS = "manual_tvs"
        private const val KEY_CAST_LOCAL_HLS = "cast_local_hls_proxy"
        private const val MAX_RECENTS = 10
    }
}
