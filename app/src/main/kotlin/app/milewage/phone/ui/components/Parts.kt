package app.milewage.phone.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.milewage.phone.ui.theme.surfaces
import kotlinx.coroutines.delay

fun interface Now {
    fun ms(): Long

    companion object {
        val SYSTEM = Now { System.currentTimeMillis() }
    }
}

val LocalTicking = staticCompositionLocalOf { true }
val LocalNow = staticCompositionLocalOf { Now.SYSTEM }

/** Formats elapsed milliseconds as `H:MM:SS` or `MM:SS` for the running shift cockpit. */
fun formatElapsedClock(elapsedMs: Long): String {
    val totalSec = maxOf(0L, elapsedMs / 1_000L)
    val h = totalSec / 3_600L
    val m = (totalSec % 3_600L) / 60L
    val s = totalSec % 60L
    val mm = m.toString().padStart(2, '0')
    val ss = s.toString().padStart(2, '0')
    return if (h > 0L) "$h:$mm:$ss" else "$mm:$ss"
}

@Composable
fun BigFigure(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    val c = if (color == Color.Unspecified) LocalContentColor.current else color
    BasicText(
        text = text,
        modifier = modifier,
        style = style.tabular().copy(color = c),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = style.fontSize, stepSize = 2.sp),
    )
}

@Composable
fun ElapsedFigure(startMs: Long, style: TextStyle, modifier: Modifier = Modifier, format: (Long) -> String = ::formatElapsedClock) {
    val now = LocalNow.current
    val ticking = LocalTicking.current
    val t by produceState(now.ms(), startMs, ticking) {
        value = now.ms()
        while (ticking) {
            delay(1_000 - (now.ms() - startMs).mod(1_000L))
            value = now.ms()
        }
    }
    BigFigure(format(t - startMs), style, modifier)
}

enum class Tone { NEUTRAL, WARNING, PROBLEM }

@Composable
fun NoticeCard(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector? = null,
    tone: Tone = Tone.NEUTRAL,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    val colors = when (tone) {
        Tone.NEUTRAL -> CardDefaults.cardColors(containerColor = MaterialTheme.surfaces.card, contentColor = MaterialTheme.colorScheme.onSurface)
        Tone.WARNING -> CardDefaults.cardColors(containerColor = MaterialTheme.surfaces.page, contentColor = MaterialTheme.colorScheme.onSurface)
        Tone.PROBLEM -> CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
    Card(
        modifier = modifier.fillMaxWidth().semantics { if (tone == Tone.PROBLEM) liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        colors = colors,
        border = if (tone == Tone.WARNING) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (body != null) {
                    Text(
                        body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (tone == Tone.PROBLEM) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                extra?.invoke()
                if (actionLabel != null || secondaryLabel != null) {
                    FlowRow(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (actionLabel != null && onAction != null) {
                            OutlinedButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(actionLabel) }
                        }
                        if (secondaryLabel != null && onSecondary != null) {
                            TextButton(onClick = onSecondary, modifier = Modifier.heightIn(min = 48.dp)) { Text(secondaryLabel) }
                        }
                    }
                }
            }
        }
    }
}
