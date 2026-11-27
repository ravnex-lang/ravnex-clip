package com.ravnex.clip.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ravnex.clip.BuildConfig
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.SupportLevel

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val matrix = remember { DeviceCapabilities.fullMatrix() }
    val hwSummary = remember { DeviceCapabilities.summaryText() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Ayarlar ve Donanım Tanılama", color = RavnexColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)

        SectionCard(
            title = "Cihaz Kodlayıcı Raporu",
            subtitle = "Bu telefondaki gerçek Android MediaCodec H.264 yetenekleri canlı sorgulandı."
        ) {
            Text(hwSummary, color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            ResolutionPreset.entries.forEach { res ->
                Text(
                    "${res.label} (${res.width}×${res.height})${if (res.optional) " · Opsiyonel" else " · Zorunlu"}",
                    color = RavnexColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(4.dp))
                matrix.filter { it.resolution == res }.forEach { entry ->
                    val color = when (entry.support) {
                        SupportLevel.SUPPORTED_HW -> RavnexColors.Success
                        SupportLevel.SUPPORTED_SW -> RavnexColors.Warning
                        SupportLevel.UNSUPPORTED -> RavnexColors.Error
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("${entry.fps.fps} FPS", color = RavnexColors.TextSecondary, fontSize = 12.sp)
                        Text(
                            "${entry.support.labelTr}${entry.encoderName?.let { " · $it" } ?: ""}",
                            color = color,
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        SectionCard(
            title = "Depolama ve Geçici Dosyalar",
            subtitle = "Galeriye kaydedilmiş klipleriniz silinmez; yalnızca uygulama içi önbellek temizlenir."
        ) {
            OutlinedButton(
                onClick = {
                    val freed = ClipPipelineController.clearCache(context)
                    ClipPipelineController.postToast("Önbellek temizlendi (${formatFileSize(freed)} açıldı) ✓")
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Geçici Video Önbelleğini Temizle", color = RavnexColors.TextPrimary)
            }
        }

        SectionCard(title = "RAVNEX Clip Hakkında") {
            Text("Sürüm: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = RavnexColors.TextPrimary, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "• Reklamsız, filigransız, zorunlu ek ücret veya uygulama içi abonelik yoktur.\n" +
                    "• Tüm video kesme, 9:16 dinamik akıllı kadraj, sabit FPS kodlama ve altyazı yakma doğrudan cihazınızda gerçekleşir.\n" +
                    "• API anahtarları yalnızca Android KeyStore ile şifrelenerek telefonunuzda saklanır.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}
