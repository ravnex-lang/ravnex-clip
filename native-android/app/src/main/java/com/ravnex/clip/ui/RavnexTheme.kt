package com.ravnex.clip.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object RavnexColors {
    val Background = Color(0xFF0B0C10)
    val Surface = Color(0xFF151722)
    val SurfaceElevated = Color(0xFF1E2130)
    val Border = Color(0xFF2B2F42)
    val Accent = Color(0xFFE53854)
    val Purple = Color(0xFF7C6BFF)
    val TextPrimary = Color(0xFFF4F6FA)
    val TextSecondary = Color(0xFFA0A7BA)
    val Success = Color(0xFF3DDC84)
    val Warning = Color(0xFFFFB74D)
    val Error = Color(0xFFFF5252)
}

private val DarkColors = darkColorScheme(
    primary = RavnexColors.Accent,
    onPrimary = Color.White,
    secondary = RavnexColors.Purple,
    onSecondary = Color.White,
    background = RavnexColors.Background,
    onBackground = RavnexColors.TextPrimary,
    surface = RavnexColors.Surface,
    onSurface = RavnexColors.TextPrimary,
    surfaceVariant = RavnexColors.SurfaceElevated,
    onSurfaceVariant = RavnexColors.TextSecondary,
    error = RavnexColors.Error
)

@Composable
fun RavnexTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}

@Composable
fun SectionCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = RavnexColors.Surface),
        border = BorderStroke(1.dp, RavnexColors.Border)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title.uppercase(),
                color = RavnexColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(text = subtitle, color = RavnexColors.TextSecondary, fontSize = 12.sp)
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChipRow(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    enabled: (T) -> Boolean = { true },
    onSelect: (T) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items.forEach { item ->
            val isSelected = item == selected
            FilterChip(
                selected = isSelected,
                enabled = enabled(item),
                onClick = { onSelect(item) },
                label = { Text(label(item), fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = RavnexColors.Accent,
                    selectedLabelColor = Color.White,
                    containerColor = RavnexColors.SurfaceElevated,
                    labelColor = RavnexColors.TextPrimary
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = enabled(item),
                    selected = isSelected,
                    borderColor = RavnexColors.Border,
                    selectedBorderColor = RavnexColors.Accent
                )
            )
        }
    }
}

@Composable
fun StatusPill(text: String, color: Color) {
    Card(
        shape = RoundedCornerShape(999.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.16f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            Text(text = text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return "%02d:%02d".format(m, s)
}

fun formatFileSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) "%.1f MB".format(mb) else "${bytes / 1024L} KB"
}
