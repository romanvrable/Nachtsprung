package io.github.romanvrable.localskydive.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Night = Color(0xFF070709)
private val Ink = Color(0xFFEDEDED)
private val Muted = Color(0xFFA1A1AA)
private val Acid = Color(0xFFC2FE0B)
private val Coral = Color(0xFFFF2A5F)
private val Panel = Color(0xFF111114)
private val Raised = Color(0xFF19191D)

private val colors = darkColorScheme(
    primary = Acid,
    onPrimary = Night,
    primaryContainer = Color(0xFF1F2A05),
    onPrimaryContainer = Acid,
    secondary = Acid,
    onSecondary = Night,
    secondaryContainer = Raised,
    onSecondaryContainer = Ink,
    tertiary = Coral,
    onTertiary = Night,
    background = Night,
    onBackground = Ink,
    surface = Night,
    onSurface = Ink,
    surfaceVariant = Raised,
    onSurfaceVariant = Muted,
    // Neutral, so raised sheets turn grey rather than green.
    surfaceTint = Ink,
    surfaceContainerLowest = Night,
    surfaceContainerLow = Panel,
    surfaceContainer = Panel,
    surfaceContainerHigh = Raised,
    surfaceContainerHighest = Panel,
    error = Coral,
    onError = Night,
    outline = Color(0xFF3A3A42),
    outlineVariant = Color(0xFF34343C),
)

/** The night theme, always: the same colours as the cursor and its bubble. */
@Composable
internal fun NachtsprungTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
