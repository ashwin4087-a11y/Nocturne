package com.example.map

/**
 * Configuration describing a MapLibre-compatible vector style and required attribution.
 */
data class MapStyleConfig(
    val styleUrl: String,
    val providerName: String,
    val attributionText: String,
    val isDark: Boolean
)

/**
 * Abstraction isolating map tile/style configuration from UI and journey logic.
 * Allows swapping public OpenFreeMap styles for a self-hosted PMTiles/Martin endpoint
 * without modifying MapLibreRenderer or screens.
 */
interface MapDataProvider {
    fun getStyleConfig(isDarkTheme: Boolean): MapStyleConfig
    fun getUserAgent(): String
}

/**
 * Default zero-paid-API vector style provider backed by OpenFreeMap (OpenMapTiles + OpenStreetMap).
 * Note: Public OpenFreeMap infrastructure is free and keyless, provided on a best-effort basis
 * without an SLA, and requires visible OpenStreetMap + OpenMapTiles attribution.
 */
class OpenFreeMapDataProvider(
    private val lightStyleUrl: String = DEFAULT_LIGHT_STYLE_URL,
    private val darkStyleUrl: String = DEFAULT_DARK_STYLE_URL,
    private val providerName: String = "OpenFreeMap",
    private val attributionText: String = DEFAULT_ATTRIBUTION
) : MapDataProvider {

    companion object {
        const val DEFAULT_LIGHT_STYLE_URL = "https://tiles.openfreemap.org/styles/positron"
        const val DEFAULT_DARK_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"
        const val DEFAULT_ATTRIBUTION = "OpenFreeMap © OpenMapTiles · © OpenStreetMap contributors"
        const val DEFAULT_USER_AGENT = "NocturneTransitCompanion/1.0 (Android; zero-paid-api)"
    }

    override fun getStyleConfig(isDarkTheme: Boolean): MapStyleConfig {
        val url = (if (isDarkTheme) darkStyleUrl else lightStyleUrl).trim()
        require(url.startsWith("https://") || url.startsWith("asset://") || url.startsWith("file://")) {
            "Map style URL must use HTTPS or local asset/file URI"
        }
        return MapStyleConfig(
            styleUrl = url,
            providerName = providerName,
            attributionText = attributionText,
            isDark = isDarkTheme
        )
    }

    override fun getUserAgent(): String = DEFAULT_USER_AGENT
}
