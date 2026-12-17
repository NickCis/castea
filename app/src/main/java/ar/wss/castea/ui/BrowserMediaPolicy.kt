package ar.wss.castea.ui

import ar.wss.castea.model.StreamInfo

/**
 * Chooses which media request the in-app browser should offer first.
 *
 * A manifest (HLS/DASH) is preferred over progressive files, and the first
 * manifest is kept: it is usually the adaptive master. Later manifests may be
 * variants or subtitle playlists, which are worse cast targets.
 */
object BrowserMediaPolicy {
    fun shouldReplace(current: StreamInfo?, candidate: StreamInfo): Boolean {
        if (current == null) return true
        if (current.playbackUrl == candidate.playbackUrl) return false
        val currentIsManifest = current.hlsUrl != null || current.dashUrl != null
        val candidateIsManifest = candidate.hlsUrl != null || candidate.dashUrl != null
        return !currentIsManifest && candidateIsManifest
    }
}
