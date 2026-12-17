package ar.wss.castea.model

/**
 * How the user asked the app to send a DLNA stream.
 *
 * AUTO respects the persisted HTTP-proxy preference and can fall back.
 * PROXY only uses the local HTTP proxies.
 * DIRECT only uses the URL as published by the page/CDN.
 */
enum class DlnaCastMode {
    AUTO,
    PROXY,
    DIRECT,
}

/**
 * Which media source to use. AUTO lets the planner try every viable source.
 */
enum class DlnaSource {
    AUTO,
    HLS,
    SERVER_TS,
    LOCAL_TS,
    FILE,
}
