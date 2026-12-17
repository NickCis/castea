package ar.wss.castea.model

enum class TvBrand { SAMSUNG, LG, GENERIC }

enum class TvProtocol { AUTO, SAMSUNG, LG }

data class TvDevice(
    val id: String,
    val name: String,
    val host: String,
    val model: String? = null,
    val brand: TvBrand = TvBrand.GENERIC,
    /** Absolute AVTransport control URL, only present for DLNA renderers. */
    val avTransportUrl: String? = null,
    val connectionManagerUrl: String? = null,
    val manual: Boolean = false,
) {
    val supportsDlna: Boolean get() = !avTransportUrl.isNullOrBlank()
    val supportsSamsung: Boolean get() = brand == TvBrand.SAMSUNG
    val supportsLg: Boolean get() = brand == TvBrand.LG
    val supportsBrowser: Boolean get() = supportsSamsung || supportsLg

    val subtitle: String
        get() = buildList {
            if (supportsDlna) add("DLNA")
            if (supportsSamsung) add("Tizen")
            if (supportsLg) add("webOS")
            if (isEmpty()) add("TV")
        }.joinToString(" · ")
}

data class ManualTv(
    val host: String,
    val name: String? = null,
    val protocol: TvProtocol = TvProtocol.AUTO,
)

data class TvDiscoveryState(
    val devices: List<TvDevice> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
) {
    val isEmpty: Boolean get() = !loading && devices.isEmpty()
}
