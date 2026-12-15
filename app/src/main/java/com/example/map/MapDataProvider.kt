package com.example.map

/**
 * Configuration describing a MapLibre-compatible vector style (remote URL or local style JSON)
 * and required OpenStreetMap attribution.
 */
data class MapStyleConfig(
    val styleUrl: String,
    val providerName: String,
    val attributionText: String,
    val isDark: Boolean,
    val styleJson: String? = null
)

/**
 * Abstraction isolating map tile/style configuration from UI and journey logic.
 * Allows swapping public OpenFreeMap styles/endpoints for a self-hosted PMTiles/Martin endpoint
 * without modifying MapLibreRenderer or screens.
 */
interface MapDataProvider {
    fun getStyleConfig(isDarkTheme: Boolean): MapStyleConfig
    fun getUserAgent(): String
}

/**
 * Default zero-paid-API vector tile provider backed by OpenFreeMap (OpenMapTiles + OpenStreetMap),
 * paired with NOCTURNE's deliberate Swiss-Utility Light and Dark navigation basemap styles.
 *
 * Usage & licensing note:
 * Public OpenFreeMap infrastructure (tiles.openfreemap.org) is keyless and provided on a
 * best-effort basis without an SLA. Visible OpenFreeMap/OpenMapTiles/OpenStreetMap attribution
 * is required and tile caching respects HTTP headers and bounded storage limits.
 */
class OpenFreeMapDataProvider(
    private val lightStyleUrl: String = DEFAULT_LIGHT_STYLE_URL,
    private val darkStyleUrl: String = DEFAULT_DARK_STYLE_URL,
    private val providerName: String = "OpenFreeMap",
    private val attributionText: String = DEFAULT_ATTRIBUTION,
    private val useCustomNocturneBasemap: Boolean = true
) : MapDataProvider {

    companion object {
        const val DEFAULT_LIGHT_STYLE_URL = "https://tiles.openfreemap.org/styles/positron"
        const val DEFAULT_DARK_STYLE_URL = "https://tiles.openfreemap.org/styles/dark"
        const val DEFAULT_ATTRIBUTION = "OpenFreeMap © OpenMapTiles · © OpenStreetMap contributors"
        const val DEFAULT_USER_AGENT = "NocturneTransitCompanion/1.0 (Android; zero-paid-api)"
        const val DEFAULT_HTTP_CACHE_BYTES = 50L * 1024L * 1024L
        const val DEFAULT_AMBIENT_CACHE_BYTES = 50L * 1024L * 1024L
    }

    override fun getStyleConfig(isDarkTheme: Boolean): MapStyleConfig {
        val url = (if (isDarkTheme) darkStyleUrl else lightStyleUrl).trim()
        require(url.startsWith("https://") || url.startsWith("asset://") || url.startsWith("file://")) {
            "Map style URL must use HTTPS or local asset/file URI"
        }
        val usesCustomStyle = useCustomNocturneBasemap &&
            url == (if (isDarkTheme) DEFAULT_DARK_STYLE_URL else DEFAULT_LIGHT_STYLE_URL)
        val styleJson = if (usesCustomStyle) {
            NocturneMapStyles.buildStyleJson(isDark = isDarkTheme)
        } else {
            null
        }
        return MapStyleConfig(
            styleUrl = url,
            providerName = providerName,
            attributionText = attributionText,
            isDark = isDarkTheme,
            styleJson = styleJson
        )
    }

    override fun getUserAgent(): String = DEFAULT_USER_AGENT
}
