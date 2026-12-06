package com.ravnex.clip.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object RavnexColors {
    val Background = Color(0xFF0B0D14)
    val Surface = Color(0xFF141724)
    val SurfaceElevated = Color(0xFF1C2032)
    val Border = Color(0xFF2B3048)
    val Accent = Color(0xFFFF2E63)
    val Purple = Color(0xFF8B5CF6)
    val TextPrimary = Color(0xFFF6F7FB)
    val TextSecondary = Color(0xFFA2AAC0)
    val Success = Color(0xFF3DDC84)
    val Warning = Color(0xFFFFB74D)
    val Error = Color(0xFFFF5252)
    val Cyan = Color(0xFF38BDF8)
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

/**
 * V4.9.2 Mobile-First Collapsible Studio Accordion Card (A11):
 *  - Minimum 48dp accessible touch target header with TalkBack semantics.
 *  - Displays live compact summary pill while collapsed so users scan all active settings in < 2 seconds.
 *  - Respects Android reduced-motion (`reducedMotion = true` uses 0 ms transitions).
 */
@Composable
fun CollapsibleSectionCard(
    title: String,
    summaryBadge: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    subtitle: String? = null,
    badgeColor: Color = RavnexColors.Purple,
    reducedMotion: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = RavnexColors.Surface),
        border = BorderStroke(1.dp, if (expanded) RavnexColors.Accent.copy(alpha = 0.45f) else RavnexColors.Border)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .semantics {
                        contentDescription = "$title, $summaryBadge, ${if (expanded) "açık" else "kapalı"}"
                    }
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title.uppercase(),
                        color = if (expanded) RavnexColors.Accent else RavnexColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!expanded && summaryBadge.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = summaryBadge,
                            color = badgeColor,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (expanded && !subtitle.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            color = RavnexColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (expanded) "▲" else "▼",
                    color = if (expanded) RavnexColors.Accent else RavnexColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            val animMs = if (reducedMotion) 0 else 160
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(animMs)) + expandVertically(tween(animMs)),
                exit = fadeOut(tween(animMs)) + shrinkVertically(tween(animMs))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                ) {
                    content()
                }
            }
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
