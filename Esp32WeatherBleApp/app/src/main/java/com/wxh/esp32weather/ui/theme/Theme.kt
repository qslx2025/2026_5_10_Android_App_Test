package com.wxh.esp32weather.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val LightColors = lightColorScheme(
    primary = JadeGreen,
    secondary = RiverBlue,
    tertiary = SunsetOrange,
    background = SoftSand,
    surface = SoftSand,
    onBackground = Ink,
    onSurface = Ink
)

private val DarkColors = darkColorScheme(
    primary = SunsetOrange,
    secondary = RiverBlue,
    tertiary = JadeGreen
)

@Composable
fun Esp32WeatherBleAppTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = Typography,
        content = content
    )
}

