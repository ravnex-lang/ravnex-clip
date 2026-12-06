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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ravnex.clip.BuildConfig
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.VideoAspectRatio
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
    onImportBackupJson: () -> Unit = {},
    onImportEncryptedKeyVault: () -> Unit = {},
    onOpenAccounts: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val matrix = remember { DeviceCapabilities.fullMatrix() }
    val hwSummary = remember { DeviceCapabilities.summaryText() }
    val hevc1080Supported = remember { DeviceCapabilities.supportsHardwareHevc(1080, 1920, 30) }
    val ultrawideCheck = remember { DeviceCapabilities.checkSupportForDimensions(2520, 1080, 30) }
    var backupBusy by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var vaultOptIn by remember { mutableStateOf(false) }
    var vaultPass1 by remember { mutableStateOf("") }
    var vaultPass2 by remember { mutableStateOf("") }
    val selectedAppLanguage by com.ravnex.clip.i18n.AppLocaleManager.selectedLanguage.collectAsState()
    var localProfile by remember { mutableStateOf(com.ravnex.clip.account.LocalAccountStore.getOrCreateProfile(context)) }
    var guestNameDraft by remember(localProfile.guestId) { mutableStateOf(localProfile.displayName) }
    var diagText by remember { mutableStateOf(com.ravnex.clip.storage.DiagnosticLogStore.readAll(context)) }

    if (showHelpDialog) {
        HelpCenterDialog(
            onDismiss = { showHelpDialog = false },
            onOpenAccounts = {
                showHelpDialog = false
                onOpenAccounts()
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_title),
                color = RavnexColors.TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold
            )
            OutlinedButton(onClick = { showHelpDialog = true }) {
                Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.studio_guide_short), fontSize = 11.sp, color = RavnexColors.Accent)
            }
        }

        // V4.5 12-Language App Selector (Persisted, Live Switch without Killing Active Render Jobs, RTL for Arabic!)
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_language_title),
            subtitle = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_language_subtitle)
        ) {
            ChoiceChipRow(
                items = com.ravnex.clip.i18n.AppLanguage.entries,
                selected = selectedAppLanguage,
                label = { lang ->
                    if (lang.isRtl) "${lang.nativeLabel} (RTL)" else lang.nativeLabel
                },
                onSelect = { lang ->
                    val busy = ClipPipelineController.state.value.isBusy
                    com.ravnex.clip.i18n.AppLocaleManager.setLanguage(
                        context = context,
                        language = lang,
                        allowSystemLocaleSync = !busy
                    )
                }
            )
        }

        // V4.5 Local Guest Profile & RAVNEX Core Foundation (NO fake login / NO V5 cloud sync)
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_guest_title),
            subtitle = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_guest_subtitle)
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill("ID: ${localProfile.guestId}", RavnexColors.Purple)
                StatusPill("Mod: Yerel Misafir", RavnexColors.Success)
                StatusPill("Core: ${com.ravnex.clip.account.V45LocalCoreContractStub.apiContractVersion}", RavnexColors.TextSecondary)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = guestNameDraft,
                onValueChange = { guestNameDraft = it },
                label = { Text("Yerel Stüdyo Adı") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = {
                    localProfile = com.ravnex.clip.account.LocalAccountStore.updateDisplayName(context, guestNameDraft)
                    ClipPipelineController.postToast("Yerel profil adı güncellendi ✓")
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_guest_save_name), fontSize = 12.sp, color = RavnexColors.TextPrimary)
            }
        }

        // V4.5 Redacted Local Diagnostics Log
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_diagnostics_title),
            subtitle = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_diagnostics_subtitle)
        ) {
            val previewLines = remember(diagText) {
                diagText.lines().filter { it.isNotBlank() }.takeLast(6).joinToString("\n")
                    .ifBlank { "Kayıtlı hata veya uyarı olayı yok." }
            }
            Text(previewLines, color = RavnexColors.TextSecondary, fontSize = 10.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        diagText = com.ravnex.clip.storage.DiagnosticLogStore.readAll(context)
                        val file = com.ravnex.clip.storage.DiagnosticLogStore.exportRedactedLogFile(context)
                        GallerySaver.shareFile(context, file, "text/plain", "RAVNEX Clip Maskeli Tanılama Günlüğü")
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_diagnostics_export), fontSize = 11.sp, color = RavnexColors.Purple)
                }
                OutlinedButton(
                    onClick = {
                        com.ravnex.clip.storage.DiagnosticLogStore.clear(context)
                        diagText = ""
                        ClipPipelineController.postToast("Tanılama günlüğü temizlendi.")
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_diagnostics_clear), fontSize = 11.sp, color = RavnexColors.TextSecondary)
                }
            }
        }

        SectionCard(
            title = "Uygulama İçi Yardım Merkezi & Başlangıç Rehberi",
            subtitle = "API anahtarı alma, ASR/LLM farkı, 401/402/404/429 çözümleri, çoklu format ve altyazı rehberi."
        ) {
            Button(
                onClick = { showHelpDialog = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
            ) {
                Text("Yardım Merkezi ve Başlangıç Rehberini Aç", fontWeight = FontWeight.Bold)
            }
        }

        SectionCard(
            title = "Cihaz Kodlayıcı Raporu (H.264 + H.265* + Çoklu Oran)",
            subtitle = "Bu cihazdaki gerçek Android MediaCodec yetenekleri canlı sorgulandı."
        ) {
            Text(hwSummary, color = RavnexColors.TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    if (hevc1080Supported) "Donanım H.265 ✓" else "H.265 Yok (H.264 aktif)",
                    if (hevc1080Supported) RavnexColors.Success else RavnexColors.TextSecondary
                )
                StatusPill(
                    "21:9 (2520×1080): ${ultrawideCheck.support.labelTr}",
                    when (ultrawideCheck.support) {
                        SupportLevel.SUPPORTED_HW -> RavnexColors.Success
                        SupportLevel.SUPPORTED_SW -> RavnexColors.Warning
                        SupportLevel.UNSUPPORTED -> RavnexColors.Error
                    }
                )
            }
            ultrawideCheck.suggestedSafeDimensions?.let { (sw, sh) ->
                Spacer(Modifier.height(4.dp))
                Text(
                    "Not: 21:9 için bu cihazda güvenli oran-korumalı boyut: ${sw}×${sh} (oran bozulmaz).",
                    color = RavnexColors.Warning,
                    fontSize = 11.sp
                )
            }
            Spacer(Modifier.height(10.dp))

            ResolutionPreset.entries.forEach { res ->
                Text(
                    "${res.label} (9:16 ${res.width}×${res.height} · 16:9 ${res.resolveDimensions(VideoAspectRatio.LANDSCAPE_16_9).first}×${res.resolveDimensions(VideoAspectRatio.LANDSCAPE_16_9).second})${if (res.optional) " · Opsiyonel" else " · Zorunlu"}",
                    color = RavnexColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                matrix.filter { it.resolution == res }.forEach { entry ->
                    val color = when (entry.support) {
                        SupportLevel.SUPPORTED_HW -> RavnexColors.Success
                        SupportLevel.SUPPORTED_SW -> RavnexColors.Warning
                        SupportLevel.UNSUPPORTED -> RavnexColors.Error
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("${entry.fps.fps} FPS", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                        Text(
                            "${entry.support.labelTr}${entry.encoderName?.let { " · $it" } ?: ""}",
                            color = color,
                            fontSize = 11.sp
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        SectionCard(
            title = "Güvenli Yedekleme & Geri Yükleme",
            subtitle = "Standart JSON yedeği klip geçmişi, SEO ve özel altyazı stillerini taşır; API anahtarlarını DAHİL ETMEZ."
        ) {
            Text(
                "Varsayılan JSON yedeği gizli anahtar içermez (güvenle paylaşılabilir/saklanabilir). Temiz kurulum öncesinde kliplerinizi Galeriye kaydedip bu yedeği alın.",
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
                                GallerySaver.shareFile(context, summary.file, "application/json", "RAVNEX Clip V4 Yedeğini Kaydet/Paylaş")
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

            Spacer(Modifier.height(12.dp))
            Text("İsteğe Bağlı: Parolalı Şifreli API Anahtar Kasası (.ravnexvault)", color = RavnexColors.Purple, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Yalnızca açık onayınız ve belirlediğiniz güçlü parola (en az 10 karakter) ile PBKDF2-SHA256 + AES-256-GCM şifrelenir. Düz metin anahtar asla dışa aktarılmaz.",
                color = RavnexColors.TextSecondary,
                fontSize = 11.sp
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Checkbox(checked = vaultOptIn, onCheckedChange = { vaultOptIn = it })
                Text(
                    "API anahtarlarımı kendi güçlü parolamla şifreleyerek dışa aktarmayı onaylıyorum.",
                    color = RavnexColors.TextPrimary,
                    fontSize = 11.sp
                )
            }
            if (vaultOptIn) {
                OutlinedTextField(
                    value = vaultPass1,
                    onValueChange = { vaultPass1 = it },
                    label = { Text("Kasa Parolası (en az 10 karakter)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = vaultPass2,
                    onValueChange = { vaultPass2 = it },
                    label = { Text("Kasa Parolasını Doğrula") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !backupBusy && vaultPass1.length >= 10 && vaultPass1 == vaultPass2,
                    onClick = {
                        backupBusy = true
                        val pwd = vaultPass1
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { BackupRestoreManager.exportEncryptedApiKeyVaultFile(context, pwd) }
                            }
                            backupBusy = false
                            result.onSuccess { vault ->
                                vaultPass1 = ""
                                vaultPass2 = ""
                                GallerySaver.shareFile(context, vault.file, "application/octet-stream", "Şifreli API Kasasını Kaydet (.ravnexvault)")
                                ClipPipelineController.postToast("${vault.providerCount} API anahtarı AES-256-GCM ile şifrelenip kasa dosyasına yazıldı ✓")
                            }.onFailure { e ->
                                ClipPipelineController.postToast("Kasa oluşturulamadı: ${e.message}")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                ) {
                    Text("Şifreli API Kasasını Dışa Aktar (.ravnexvault)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                enabled = !backupBusy,
                onClick = onImportEncryptedKeyVault,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Şifreli API Kasasından Geri Yükle (.ravnexvault)", fontSize = 12.sp, color = RavnexColors.TextPrimary)
            }
        }

        SectionCard(
            title = "İmza Durumu, Sürüm ve Uyumluluk",
            subtitle = "Şeffaf sertifika, TEST/RELEASE ayrımı ve veri koruma durumu"
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    text = if (BuildConfig.IS_PERMANENT_RELEASE_SIGNED) "Kalıcı Dağıtım İmzası (RELEASE) ✓" else "Geçici TEST İmzası ⚠",
                    color = if (BuildConfig.IS_PERMANENT_RELEASE_SIGNED) RavnexColors.Success else RavnexColors.Warning
                )
                StatusPill("v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", RavnexColors.Purple)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "• Paket Kimliği: ${context.packageName} (V1–V4.2 ile birebir korunmuştur)\n" +
                    "• Şifreli Anahtar Deposu: ${ApiKeyStore.FILE_NAME}\n" +
                    "• Korunan Dallar: V1 (stable/v1-2e9e4da), V2 (stable/v2), V3 (stable/v3), V4 (stable/v4), V4.1 (stable/v4.1), V4.2 (feature/ravnex-clip-v4.2).\n" +
                    "• İmza Gerçeği: Geçici TEST imzalı sürümler arasında kurulum öncesi yedek alınmalı; GitHub Secrets'a kalıcı RAVNEX_KEYSTORE_* eklendiğinde sonraki tüm RELEASE güncellemeleri veri kayıpsız doğrudan üstüne kurulur.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        SectionCard(
            title = "Çevrimdışı Türkçe Konuşma Tanıma (ASR) Durumu",
            subtitle = "Şeffaf teknik değerlendirme"
        ) {
            Text(
                "Anahtarsız tamamen çevrimdışı Türkçe ASR (örn. Sherpa-ONNX Whisper) için APK'ya 75–240 MB model gömülmesi gerekir. " +
                    "Uygulamayı hafif tutmak için otomatik Türkçe ASR ücretsiz Groq Whisper / Gemini Audio / kendi yerel sunucunuz üzerinden çalışır; " +
                    "ASR başarısız olduğunda sessizce atlanmaz — tekrar deneme, doğrudan SRT/VTT yapıştırma veya altyazısız devam seçeneği sunulur.",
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

        SectionCard(title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.settings_about_title)) {
            Text("Sürüm: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = RavnexColors.TextPrimary, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "• Çoklu format yerel video stüdyosu: 9:16, 16:9, 1:1, 4:5, 4:3, 3:4, 21:9, Orijinal ve Özel boyut.\n" +
                    "• 12 uygulama dili (RTL Arapça & en-GB/en-US dahil) + 12 dil altyazı çevirisi (CJK/Arapça uyumlu) + 26 sabit boyutlu stil.\n" +
                    "• Canlı katalog destekli AI Kalite Profilleri (Hızlı/Dengeli/Maksimum), Android 15/16 mediaProcessing FGS, v5 kontrol noktası.\n" +
                    "• Reklamsız, zorunlu filigransız (isteğe bağlı kişisel saydam filigran), aboneliksiz; Ücretsiz Mod varsayılan açıktır.",
                color = RavnexColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}
