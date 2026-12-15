package com.example.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GpsNotFixed
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.example.data.model.JourneyEntity
import com.example.data.model.RouteDeviationState

@Composable
fun RouteDeviationBanner(
    journey: JourneyEntity,
    modifier: Modifier = Modifier,
    onlyShowDeviations: Boolean = false
) {
    val devState = when {
        journey.gpsStale -> RouteDeviationState.STALE_GPS
        journey.routeDistanceSource != "MAPPED_ROUTE" -> RouteDeviationState.UNAVAILABLE_GEOMETRY
        else -> try {
            RouteDeviationState.valueOf(journey.deviationState)
        } catch (_: Exception) {
            RouteDeviationState.NORMAL
        }
    }

    if (onlyShowDeviations &&
        devState != RouteDeviationState.CONFIRMED_DEVIATION &&
        devState != RouteDeviationState.POSSIBLE_DEVIATION
    ) {
        return
    }

    val crossTrackKm = (journey.crossTrackDistanceKm * 10).toInt() / 10.0

    when (devState) {
        RouteDeviationState.CONFIRMED_DEVIATION -> {
            NocturneAlertBanner(
                title = "Off expected corridor · ${crossTrackKm} km",
                message = "Detour or alternate route detected. Arrival estimate and wake-up timing are adjusting.",
                tone = NocturneTone.ERROR,
                icon = Icons.AutoMirrored.Filled.AltRoute,
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("route_deviation_alert_banner")
            )
        }

        RouteDeviationState.POSSIBLE_DEVIATION -> {
            NocturneAlertBanner(
                title = "Possible route change · ±${crossTrackKm} km",
                message = "Waiting for consecutive GPS fixes to confirm whether the route shifted.",
                tone = NocturneTone.WARNING,
                icon = Icons.Default.Warning,
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("route_deviation_alert_banner")
            )
        }

        RouteDeviationState.STALE_GPS -> {
            NocturneAlertBanner(
                title = "GPS updates delayed",
                message = "Waiting for a fresh fix before checking corridor alignment.",
                tone = NocturneTone.WARNING,
                icon = Icons.Default.GpsNotFixed,
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("route_deviation_alert_banner")
            )
        }

        RouteDeviationState.UNAVAILABLE_GEOMETRY -> {
            NocturneAlertBanner(
                title = "Distance-based estimate",
                message = "No mapped route geometry active (${journey.routeCircuityFactor}x corridor factor). Deviation alerts unavailable.",
                tone = NocturneTone.INFO,
                icon = Icons.Default.Info,
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("route_deviation_alert_banner")
            )
        }

        RouteDeviationState.NORMAL -> {
            NocturneAlertBanner(
                title = "On expected corridor",
                message = "Within ±${crossTrackKm} km of mapped route.",
                tone = NocturneTone.SUCCESS,
                icon = Icons.Default.CheckCircle,
                modifier = modifier
                    .fillMaxWidth()
                    .testTag("route_deviation_alert_banner")
            )
        }
    }
}
