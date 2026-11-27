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
import com.ravnex.clip.ai.ApiKeyStore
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
            title = "Güncelleme, İmza ve Veri Koruma (V1 -> V2)",
            subtitle = "Mevcut API anahtarlarınız, ayarlarınız ve üretilen klipleriniz korunur."
        ) {
            Text(
                "• Paket Kimliği: ${context.packageName} (V1 ile birebir korunmuştur)\n" +
                    "• Sürüm: ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})\n" +
                    "• Şifreli Anahtar Deposu: ${ApiKeyStore.FILE_NAME} (V1 anahtarları otomatik okunur)\n" +
                    "• Geri Dönüş: V1 başlangıç sürümü depoda stable/v1-2e9e4da dalı ve v1.0.0-baseline-2e9e4da etiketiyle korunmaktadır.\n" +
                    "• Önemli İmza Notu: Farklı geçici CI anahtarıyla imzalanan APK doğrudan üstüne kurulursa Android imza uyuşmazlığı verir; veri kaybı yaşamamak için önce kliplerinizi Galeriye kaydedin veya GitHub Secrets'a kalıcı RAVNEX_KEYSTORE_BASE64 tanımlayın.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        SectionCard(
            title = "Çevrimdışı Türkçe Konuşma Tanıma (ASR) Durumu",
            subtitle = "Şeffaf teknik değerlendirme"
        ) {
            Text(
                "Anahtarsız tamamen çevrimdışı Türkçe ASR (örn. Sherpa-ONNX Whisper/Zipformer) için Android APK içine 75–240 MB model + özel yerel AAR kütüphanesi gömülmesi gerekir. " +
                    "Uygulama boyutunu ve RAM kullanımını şişirmemek için V2 sürümünde otomatik Türkçe ASR ücretsiz Groq Whisper / Gemini Audio / kendi yerel sunucunuz üzerinden çalışır; " +
                    "çevrimdışı senaryolarda SRT içe aktarımı ve tam manuel altyazı editörü eksiksiz desteklenir.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        SectionCard(
            title = "Depolama ve Geçici Önbellek",
            subtitle = "Üretilmiş klipleriniz, geçmiş kayıtlarınız ve galeri dosyalarınız SİLİNMEZ; yalnızca geçici dosyalar temizlenir."
        ) {
            OutlinedButton(
                onClick = {
                    val freed = ClipPipelineController.clearCache(context)
                    ClipPipelineController.postToast("Geçici önbellek temizlendi (${formatFileSize(freed)} açıldı) ✓")
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Geçici Video & ASR Önbelleğini Temizle", color = RavnexColors.TextPrimary)
            }
        }

        SectionCard(title = "RAVNEX Clip Hakkında") {
            Text("Sürüm: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = RavnexColors.TextPrimary, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "• Reklamsız, filigransız, zorunlu ücretli API veya abonelik yoktur.\n" +
                    "• Varsayılan Ücretsiz Mod harcama koruması ücretli API çağrılarını açık izniniz olmadan engeller.\n" +
                    "• Video kesme, 9:16 dinamik/bölünmüş ekran kadraj, CFR FPS kodlama, piksel genişlikli altyazı yakma ve kapak üretimi cihazınızda gerçekleşir.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}
