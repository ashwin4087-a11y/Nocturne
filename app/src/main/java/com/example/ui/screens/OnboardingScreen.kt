package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.ui.components.ActionRow
import com.example.ui.components.BottomPanel
import com.example.ui.components.NocturneBrandLogo
import com.example.ui.components.NocturneButton
import com.example.ui.components.NocturneHairlineDivider
import com.example.ui.components.NocturneScreenScaffoldBackground
import com.example.ui.components.NocturneScreenTopBar
import com.example.ui.components.SectionHeader
import com.example.ui.theme.NocturneTheme

@Composable
fun OnboardingScreen(
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = NocturneTheme.colors
    val spacing = NocturneTheme.spacing

    NocturneScreenScaffoldBackground(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            NocturneScreenTopBar(
                title = "Nocturne",
                leadingContent = {
                    NocturneBrandLogo(
                        size = NocturneTheme.sizes.topBarLogoSize,
                        onDarkSurface = colors.isDark,
                        hasBackgroundPadding = false,
                        contentDescription = "NOCTURNE Official Logo"
                    )
                }
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = spacing.screenMargin),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                item {
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "OVERNIGHT TRANSIT COMPANION",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.muted
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Wake by arrival estimate, not guesswork.",
                        style = MaterialTheme.typography.displayLarge,
                        color = colors.ink
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Someone ought to know when you get there.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.muted
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    SectionHeader(title = "How NOCTURNE protects your sleep")
                    Spacer(modifier = Modifier.height(8.dp))
                    NocturneHairlineDivider()
                }

                item {
                    ActionRow(
                        title = "Live arrival window, not a fixed timer",
                        subtitle = "Tracks speed, verified highway or rail distance, and stops along your journey."
                    )
                    ActionRow(
                        title = "Honest uncertainty & deviation alerts",
                        subtitle = "Widens ranges when GPS weakens and flags confirmed detours only against verified geometry."
                    )
                    ActionRow(
                        title = "Offline alarm & reliable snooze",
                        subtitle = "Wake-up alarms trigger locally without mobile data via Android AlarmManager."
                    )
                    ActionRow(
                        title = "Strictly on your device",
                        subtitle = "GPS tracks, tickets, and history stay in local Room storage with zero paid APIs or cloud uploads.",
                        showBottomDivider = false
                    )
                }
            }

            BottomPanel {
                NocturneButton(
                    text = "Continue to calibration",
                    onClick = onContinue,
                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                    testTag = "onboarding_continue_button",
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
