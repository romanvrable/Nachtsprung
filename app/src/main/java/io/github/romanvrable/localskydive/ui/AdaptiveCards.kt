package io.github.romanvrable.localskydive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun AdaptiveCards(content: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
    ) {
        val twoColumns = maxWidth >= 600.dp
        val cardModifier = if (twoColumns) {
            Modifier.width((maxWidth - 16.dp) / 2)
        } else {
            Modifier.fillMaxWidth()
        }
        FlowRow(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            maxItemsInEachRow = if (twoColumns) 2 else 1,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            content(cardModifier)
        }
    }
}
