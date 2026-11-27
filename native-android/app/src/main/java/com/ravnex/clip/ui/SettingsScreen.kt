package com.ravnex.clip.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ravnex.clip.BuildConfig
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.storage.GallerySaver
import com.ravnex.clip.video.DeviceCapabilities
import com.ravnex.clip.video.SupportLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onImportBackupJson: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val matrix = remember { DeviceCapabilities.fullMatrix() }
    val hwSummary = remember { DeviceCapabilities.summaryText() }
    var backupBusy by remember { mutableStateOf(false) }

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
            title = "Güvenli Yedekleme & Geri Yükleme",
            subtitle = "Klip geçmişi, SEO/meta verileri ve özel altyazı stillerini sürüm geçişlerinde güvenle taşıyın."
        ) {
            Text(
                "Güvenlik gereği API anahtarları ve OAuth jetonları yedek dosyasına KESİNLİKLE dahil edilmez (Android Keystore donanıma bağlıdır). Temiz kurulum sonrası API anahtarları bir defa yeniden girilir; medya dosyalarınız için önce klipleri Galeriye kaydedin.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !backupBusy,
                    onClick = {
                        backupBusy = true
                        scope.launch {
                            val summary = withContext(Dispatchers.IO) {
                                runCatching { BackupRestoreManager.exportBackupFile(context) }.getOrNull()
                            }
                            backupBusy = false
                            if (summary != null) {
                                GallerySaver.shareFile(context, summary.file, "application/json", "RAVNEX Clip Yedeğini Kaydet/Paylaş")
                                ClipPipelineController.postToast("Yedek hazırlandı (${summary.jobCount} iş, ${summary.customStyleCount} stil · ${formatFileSize(summary.file.length())}) — API anahtarı içermez ✓")
                            } else {
                                ClipPipelineController.postToast("Yedek dosyası oluşturulamadı.")
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) {
                    Text(if (backupBusy) "Hazırlanıyor…" else "Yedekle (JSON)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    enabled = !backupBusy,
                    onClick = onImportBackupJson,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Geri Yükle", fontSize = 12.sp, color = RavnexColors.TextPrimary)
                }
            }
        }

        SectionCard(
            title = "İmza Durumu, Sürüm ve Geri Dönüş (V1 / V2 / V3)",
            subtitle = "Şeffaf sertifika ve veri koruma durumu"
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    text = if (BuildConfig.IS_PERMANENT_RELEASE_SIGNED) "Kalıcı Dağıtım İmzası ✓" else "Geçici Test İmzası ⚠",
                    color = if (BuildConfig.IS_PERMANENT_RELEASE_SIGNED) RavnexColors.Success else RavnexColors.Warning
                )
                StatusPill("v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", RavnexColors.Purple)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "• Paket Kimliği: ${context.packageName} (V1/V2 ile birebir korunmuştur)\n" +
                    "• Şifreli Anahtar Deposu: ${ApiKeyStore.FILE_NAME}\n" +
                    "• Kararlı Yedekler: V1 (stable/v1-2e9e4da) ve V2 (stable/v2 · v2.0.0-baseline-26628bd) depoda dokunulmadan saklanır.\n" +
                    "• Önemli İmza Gerçeği: V2 geçici bir CI sertifikasıyla imzalandığı için özel anahtarı geri getirilemez; bu nedenle V2'den kalıcı imzalı V3'e ilk geçişte bir defalık temiz kurulum gerekir. GitHub Secrets'a kalıcı RAVNEX_KEYSTORE_* eklendikten sonraki tüm V3+ güncellemeleri veri kayıpsız doğrudan üstüne kurulur.",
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
                    "Uygulama boyutunu ve RAM kullanımını şişirmemek için V3 sürümünde otomatik Türkçe ASR ücretsiz Groq Whisper / Gemini Audio / kendi yerel sunucunuz üzerinden çalışır; " +
                    "ASR başarısız olduğunda sessizce atlanmaz, tekrar deneme veya altyazısız devam seçeneği sunulur. Çevrimdışı senaryolarda SRT içe aktarımı ve tam manuel altyazı editörü eksiksiz desteklenir.",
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

        SectionCard(title = "RAVNEX Clip V3 Hakkında") {
            Text("Sürüm: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = RavnexColors.TextPrimary, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "• Reklamsız, filigransız, zorunlu ücretli API veya abonelik yoktur.\n" +
                    "• Varsayılan Ücretsiz Mod harcama koruması ücretli API çağrılarını açık izniniz olmadan engeller.\n" +
                    "• Video kesme, 9:16 ses-görsel akıllı kadraj V3, BT.709 CFR FPS kodlama, dengeli 2 satır altyazı yakma ve yüz-güvenli kapak üretimi cihazınızda gerçekleşir.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}
