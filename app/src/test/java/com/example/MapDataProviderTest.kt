package com.example

import com.example.map.OpenFreeMapDataProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapDataProviderTest {

    @Test
    fun `OpenFreeMapDataProvider selects distinct light and dark styles with OSM attribution`() {
        val provider = OpenFreeMapDataProvider()

        val light = provider.getStyleConfig(isDarkTheme = false)
        val dark = provider.getStyleConfig(isDarkTheme = true)

        assertFalse(light.isDark)
        assertTrue(dark.isDark)
        assertTrue(light.styleUrl.startsWith("https://"))
        assertTrue(dark.styleUrl.startsWith("https://"))
        assertTrue(light.styleUrl != dark.styleUrl)
        assertTrue(light.attributionText.contains("OpenStreetMap", ignoreCase = true))
        assertTrue(dark.attributionText.contains("OpenStreetMap", ignoreCase = true))
        assertTrue(provider.getUserAgent().contains("Nocturne"))
    }

    @Test
    fun `OpenFreeMapDataProvider supports configurable self-hosted endpoints`() {
        val provider = OpenFreeMapDataProvider(
            lightStyleUrl = "https://tiles.example.org/styles/light.json",
            darkStyleUrl = "https://tiles.example.org/styles/dark.json",
            providerName = "SelfHostedMartin",
            attributionText = "© OpenStreetMap contributors"
        )

        val dark = provider.getStyleConfig(isDarkTheme = true)
        assertEquals("https://tiles.example.org/styles/dark.json", dark.styleUrl)
        assertEquals("SelfHostedMartin", dark.providerName)
        assertEquals("© OpenStreetMap contributors", dark.attributionText)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `OpenFreeMapDataProvider rejects cleartext HTTP style URLs`() {
        val provider = OpenFreeMapDataProvider(
            lightStyleUrl = "http://insecure.example.org/style.json"
        )
        provider.getStyleConfig(isDarkTheme = false)
    }
}
