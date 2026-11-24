package com.agate.gamebooster.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.kernel.XiaomiTouchController
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.theme.*

@Composable
fun TouchProfileScreen(
    onBack: () -> Unit
) {
    var profile by remember { mutableStateOf(TouchProfile.PRESET_FPS_EXTREME) }
    val touchController = remember { XiaomiTouchController() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) {
                Text("< Back", color = AccentCyan)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "TOUCH HARDWARE TUNER",
                color = AccentRed,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Text(
            text = "Driver: /dev/xiaomi-touch (High-Speed Touch Controller)",
            color = TextSecondary,
            fontSize = 11.sp,
            modifier = Modifier.padding(start = 12.dp)
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Preset Selector Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Button(
                onClick = { profile = TouchProfile.PRESET_FPS_EXTREME },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (profile.name == TouchProfile.PRESET_FPS_EXTREME.name) AccentRed else CardDark
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("FPS Extreme", color = TextPrimary, fontSize = 11.sp)
            }

            Button(
                onClick = { profile = TouchProfile.PRESET_MOBA },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (profile.name == TouchProfile.PRESET_MOBA.name) AccentRed else CardDark
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("MOBA", color = TextPrimary, fontSize = 11.sp)
            }

            Button(
                onClick = { profile = TouchProfile.PRESET_RHYTHM },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (profile.name == TouchProfile.PRESET_RHYTHM.name) AccentRed else CardDark
                ),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Rhythm", color = TextPrimary, fontSize = 11.sp)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 1. Tap Sensitivity (Mode 2)
        TouchSliderCard(
            title = "Tap Sensitivity",
            description = "Initial response threshold when fingertip contacts the glass digitizer.",
            value = profile.tapSensitivity.toFloat(),
            range = 1f..5f,
            steps = 3,
            displayValue = "${profile.tapSensitivity} / 5",
            onValueChange = { profile = profile.copy(name = "Custom", tapSensitivity = it.toInt()) }
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 2. Follow Performance (Mode 3)
        TouchSliderCard(
            title = "Follow / Swipe Performance",
            description = "Eliminates swipe delay when dragging analog stick or swiping crosshair camera.",
            value = profile.followPerformance.toFloat(),
            range = 1f..5f,
            steps = 3,
            displayValue = "${profile.followPerformance} / 5",
            onValueChange = { profile = profile.copy(name = "Custom", followPerformance = it.toInt()) }
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 3. Aim Sensitivity (Mode 4)
        TouchSliderCard(
            title = "Aim Micro-Precision",
            description = "Optimized for shooter games: tracks fine sub-pixel camera micro-adjustments smoothly.",
            value = profile.aimSensitivity.toFloat(),
            range = 1f..5f,
            steps = 3,
            displayValue = "${profile.aimSensitivity} / 5",
            onValueChange = { profile = profile.copy(name = "Custom", aimSensitivity = it.toInt()) }
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 4. Tap Stability (Mode 5)
        TouchSliderCard(
            title = "Multi-Tap Stability",
            description = "Suppresses jitter and accidental double-tap events during rapid button tapping.",
            value = profile.tapStability.toFloat(),
            range = 1f..5f,
            steps = 3,
            displayValue = "${profile.tapStability} / 5",
            onValueChange = { profile = profile.copy(name = "Custom", tapStability = it.toInt()) }
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 5. Edge Filter (Mode 7)
        TouchSliderCard(
            title = "Edge Touch Filter",
            description = "0 = Zero Deadzone (edges trigger immediately), 3 = Maximum palm rejection.",
            value = profile.edgeFilter.toFloat(),
            range = 0f..3f,
            steps = 2,
            displayValue = if (profile.edgeFilter == 0) "0 (Zero Deadzone)" else "${profile.edgeFilter}",
            onValueChange = { profile = profile.copy(name = "Custom", edgeFilter = it.toInt()) }
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 6. Polling Report Rate (Mode 9)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = CardDark),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(text = "Touch Report Rate", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(text = "Digitizer scan rate frequency in Hertz.", color = TextSecondary, fontSize = 11.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    listOf(120, 240, 480).forEach { rate ->
                        OutlinedButton(
                            onClick = { profile = profile.copy(reportRate = rate) },
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (profile.reportRate == rate) AccentRed else BorderDark
                            )
                        ) {
                            Text("$rate Hz", color = if (profile.reportRate == rate) AccentRed else TextPrimary)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Apply Button
        Button(
            onClick = {
                touchController.applyTouchProfile(profile)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AccentRed),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text("APPLY TOUCH PROFILE TO KERNEL", color = TextPrimary, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun TouchSliderCard(
    title: String,
    description: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    displayValue: String,
    onValueChange: (Float) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = title, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(text = displayValue, color = AccentRed, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Text(text = description, color = TextSecondary, fontSize = 11.sp)
            Slider(
                value = value,
                onValueChange = onValueChange,
                valueRange = range,
                steps = steps,
                colors = SliderDefaults.colors(thumbColor = AccentRed, activeTrackColor = AccentRed)
            )
        }
    }
}
