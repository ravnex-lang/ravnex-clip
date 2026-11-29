package com.ravnex.clip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ravnex.clip.R
import com.ravnex.clip.i18n.appStr
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleStyle

/**
 * V4.5 Controlled Subtitle Preset Hierarchy (fixes 5219.jpg category vs preset chip visual collision):
 *  - Subsection A: Compact outlined "Stil kategorileri" filter chips (subtle purple tint; filtering NEVER alters active preset).
 *  - Explicit HorizontalDivider separation.
 *  - Subsection B: Distinct elevated "Hazır altyazı stilleri (26)" cards with real miniature color-swatch preview
 *    (background, text, highlight dot), preset title, category tag, and bold crimson selection ring + checkmark.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitlePresetStudioSelector(
    selectedCategory: String,
    onSelectCategory: (String) -> Unit,
    selectedPreset: SubtitlePreset,
    onSelectPreset: (SubtitlePreset) -> Unit
) {
    val allLabel = appStr(R.string.sub_category_all)
    val categories = remember { listOf("__ALL__") + SubtitlePreset.entries.map { it.categoryTr }.distinct() }
    val activeCategoryKey = if (selectedCategory == "Tümü" || selectedCategory == allLabel) "__ALL__" else selectedCategory
    val filteredPresets = remember(activeCategoryKey) {
        if (activeCategoryKey == "__ALL__") SubtitlePreset.entries
        else SubtitlePreset.entries.filter { it.categoryTr == activeCategoryKey }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // --- SUBSECTION A: Compact Category Filters ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = appStr(R.string.sub_categories_title),
                color = RavnexColors.Purple,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = selectedPreset.labelTr,
                color = RavnexColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = appStr(R.string.sub_categories_hint),
            color = RavnexColors.TextSecondary,
            fontSize = 10.sp
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            categories.forEach { catKey ->
                val isCatSelected = catKey == activeCategoryKey
                val label = if (catKey == "__ALL__") allLabel else catKey
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isCatSelected) RavnexColors.Purple.copy(alpha = 0.24f)
                            else RavnexColors.Background
                        )
                        .border(
                            width = if (isCatSelected) 1.3.dp else 1.dp,
                            color = if (isCatSelected) RavnexColors.Purple else RavnexColors.Border,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable { onSelectCategory(if (catKey == "__ALL__") "Tümü" else catKey) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = label,
                        color = if (isCatSelected) Color.White else RavnexColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (isCatSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }

        // --- CLEAR VISUAL DIVIDER ---
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(thickness = 1.dp, color = RavnexColors.Border)
        Spacer(Modifier.height(10.dp))

        // --- SUBSECTION B: Distinct Preset Cards (26) ---
        Text(
            text = appStr(R.string.sub_presets_title, filteredPresets.size),
            color = RavnexColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            filteredPresets.forEach { preset ->
                val isSel = preset == selectedPreset
                val previewStyle = remember(preset) { SubtitleStyle().withPreset(preset) }
                val swatchBg = if (previewStyle.backgroundAlpha > 30) {
                    Color(previewStyle.backgroundColor).copy(alpha = (previewStyle.backgroundAlpha / 255f).coerceIn(0.35f, 1f))
                } else {
                    Color(0xFF0E1018)
                }
                val swatchText = Color(previewStyle.textColor)
                val swatchAccent = Color(previewStyle.highlightColor)

                Column(
                    modifier = Modifier
                        .widthIn(min = 104.dp, max = 160.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (isSel) RavnexColors.Accent.copy(alpha = 0.18f)
                            else RavnexColors.SurfaceElevated
                        )
                        .border(
                            width = if (isSel) 1.8.dp else 1.dp,
                            color = if (isSel) RavnexColors.Accent else RavnexColors.Border,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelectPreset(preset) }
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Miniature live style preview bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(swatchBg)
                            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Aa Bb",
                            color = swatchText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1
                        )
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(swatchAccent)
                        )
                    }
                    Text(
                        text = if (isSel) "✓ ${preset.labelTr}" else preset.labelTr,
                        color = if (isSel) Color.White else RavnexColors.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = preset.categoryTr,
                        color = RavnexColors.TextSecondary,
                        fontSize = 9.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
