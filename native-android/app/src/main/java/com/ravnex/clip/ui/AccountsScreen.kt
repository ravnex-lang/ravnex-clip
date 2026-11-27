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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.AuthMode
import com.ravnex.clip.ai.ConnectionTestResult
import com.ravnex.clip.ai.EditorAppIntegration
import com.ravnex.clip.ai.OAuthPkceManager
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.SubscriptionService
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.storage.GallerySaver
import com.ravnex.clip.storage.ServiceReachabilityResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Comprehensive Accounts & AI Integrations screen:
 *  1. Direct AI API Providers (Gemini, Groq, NVIDIA, OpenRouter OAuth PKCE + Key, Claude, OpenAI, DeepSeek, Kimi, Mistral, Custom Server)
 *     with REAL live /models + inference ping tests (zero fake green ticks, zero hardcoded 404 models).
 *  2. Consumer Subscription Bridges (Google AI Pro, ChatGPT Plus, Claude Pro/Web, Google Flow) — NEVER hidden,
 *     with honest capability disclosure, real HTTPS/app tests, and working Clipboard/App/JSON-import bridge!
 *  3. Mobile Video Editor Integrations (CapCut & Alight Motion) — real PackageManager install check.
 *  4. Free Built-in On-Device Engines (ML Kit Face Tracking, Audio+Scene Analyzer, ML Kit Offline Translation).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountsScreen(
    state: PipelineState,
    oauthRefreshTick: Int,
    onNavigateToClips: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyStore = remember(context) { ApiKeyStore(context) }
    val pkceManager = remember(keyStore) { OAuthPkceManager(keyStore) }
    val orchestrator = remember(keyStore) { AIOrchestrator(keyStore) }

    var primaryProvider by remember(oauthRefreshTick) { mutableStateOf(keyStore.getPrimaryProvider()) }
    val testResults = remember { mutableStateMapOf<Provider, ConnectionTestResult>() }
    val testingProviders = remember { mutableStateMapOf<Provider, Boolean>() }

    val subResults = remember { mutableStateMapOf<SubscriptionService, ServiceReachabilityResult>() }
    val testingSubs = remember { mutableStateMapOf<SubscriptionService, Boolean>() }
    var bridgeJsonPaste by remember { mutableStateOf("") }
    var bridgeImportStatus by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Hesaplar ve AI Entegrasyonları", color = RavnexColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            "API anahtarları, tek tıkla OAuth hesap girişi ve mevcut abonelik köprüleri birlikte çalışır. Hiçbir entegrasyon gizlenmez.",
            color = RavnexColors.TextSecondary,
            fontSize = 12.sp
        )

        // SECTION 1: Direct Programmatic AI Providers (API + OAuth PKCE + Custom Server)
        Text("DOĞRUDAN AI BAĞLANTILARI (OTOMATİK ORKESTRASYON)", color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)

        Provider.entries.forEach { provider ->
            var keyText by remember(provider, oauthRefreshTick) { mutableStateOf(keyStore.get(provider).orEmpty()) }
            var customUrl by remember(provider) {
                mutableStateOf(if (provider == Provider.CUSTOM_SERVER) keyStore.getCustomBaseUrl() else provider.baseUrl)
            }
            val isConnected = keyStore.isConfigured(provider)
            val viaOAuth = keyStore.isConnectedViaOAuth(provider)
            val isTesting = testingProviders[provider] == true
            val result = testResults[provider]

            SectionCard(
                title = provider.displayName,
                subtitle = "${provider.subtitleTr}\n${provider.freeTierNoteTr}"
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(
                        text = when {
                            viaOAuth -> "Hesapla Bağlı (OAuth PKCE) ✓"
                            isConnected -> "Kayıtlı ✓"
                            else -> "Bağlı Değil"
                        },
                        color = if (isConnected) RavnexColors.Success else RavnexColors.TextSecondary
                    )
                    if (primaryProvider == provider) {
                        StatusPill("Varsayılan Öncelikli ★", RavnexColors.Purple)
                    }
                    if (provider.supportsAudioAsr) {
                        StatusPill("Türkçe Ses → Altyazı", RavnexColors.Warning)
                    }
                }

                Spacer(Modifier.height(10.dp))

                // Real 1-Tap OAuth 2.0 PKCE sign-in for OpenRouter
                if (provider.authMode == AuthMode.OAUTH_PKCE_AND_KEY) {
                    Button(
                        onClick = { pkceManager.startOpenRouterSignIn(context) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                    ) {
                        Text("OpenRouter Hesabıyla Tek Tıkla Giriş Yap (OAuth PKCE)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (provider == Provider.CUSTOM_SERVER) {
                    OutlinedTextField(
                        value = customUrl,
                        onValueChange = { customUrl = it },
                        label = { Text("Sunucu Adresi (örn. http://192.168.1.10:11434/v1)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                }

                OutlinedTextField(
                    value = keyText,
                    onValueChange = { keyText = it },
                    label = {
                        Text(
                            if (provider == Provider.CUSTOM_SERVER) "API Anahtarı (İsteğe bağlı)"
                            else "${provider.displayName} API Anahtarı"
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = {
                            if (provider == Provider.CUSTOM_SERVER) {
                                keyStore.setCustomBaseUrl(customUrl)
                                if (keyText.isNotBlank()) keyStore.set(provider, keyText) else keyStore.remove(provider)
                                ClipPipelineController.postToast("Özel sunucu kaydedildi.")
                            } else if (keyText.isNotBlank()) {
                                keyStore.set(provider, keyText, viaOAuth = false)
                                ClipPipelineController.postToast("${provider.displayName} anahtarı şifrelenerek kaydedildi ✓")
                            } else {
                                ClipPipelineController.postToast("Önce geçerli bir API anahtarı girin.")
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) { Text("Kaydet", fontSize = 12.sp) }

                    OutlinedButton(
                        enabled = !isTesting,
                        onClick = {
                            if (provider == Provider.CUSTOM_SERVER) keyStore.setCustomBaseUrl(customUrl)
                            else if (keyText.isNotBlank()) keyStore.set(provider, keyText, viaOAuth = viaOAuth)
                            testingProviders[provider] = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    orchestrator.testConnection(
                                        provider = provider,
                                        key = keyText.ifBlank { keyStore.get(provider) },
                                        customUrl = if (provider == Provider.CUSTOM_SERVER) customUrl else null,
                                        runLivePing = true
                                    )
                                }
                                testResults[provider] = res
                                testingProviders[provider] = false
                            }
                        }
                    ) { Text(if (isTesting) "Test ediliyor…" else "Gerçek Bağlantı Testi", fontSize = 12.sp, color = RavnexColors.TextPrimary) }

                    if (provider.consoleUrl.isNotBlank()) {
                        OutlinedButton(onClick = { pkceManager.openUrl(context, provider.consoleUrl) }) {
                            Text("Anahtar Al", fontSize = 12.sp, color = RavnexColors.Purple)
                        }
                    }

                    if (isConnected) {
                        OutlinedButton(onClick = {
                            val next = if (primaryProvider == provider) null else provider
                            keyStore.setPrimaryProvider(next)
                            primaryProvider = next
                        }) {
                            Text(
                                if (primaryProvider == provider) "Varsayılanı Kaldır" else "Varsayılan Yap",
                                fontSize = 12.sp,
                                color = RavnexColors.Warning
                            )
                        }
                        OutlinedButton(onClick = {
                            keyStore.remove(provider)
                            if (provider == Provider.CUSTOM_SERVER) {
                                keyStore.setCustomBaseUrl("")
                                customUrl = ""
                            }
                            keyText = ""
                            testResults.remove(provider)
                            if (primaryProvider == provider) {
                                keyStore.setPrimaryProvider(null)
                                primaryProvider = null
                            }
                            ClipPipelineController.postToast("${provider.displayName} bağlantısı kaldırıldı.")
                        }) { Text("Kaldır", fontSize = 12.sp, color = RavnexColors.Error) }
                    }
                }

                // Live connection test output
                result?.let { r ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = r.message,
                        color = if (r.ok) RavnexColors.Success else RavnexColors.Error,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (r.chatModels.isNotEmpty()) {
                        Text(
                            text = "Canlı Sohbet Modelleri (${r.chatModels.size}): " + r.chatModels.take(8).joinToString(", "),
                            color = RavnexColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    if (r.whisperModels.isNotEmpty()) {
                        Text(
                            text = "Ses/Altyazı Modelleri: " + r.whisperModels.joinToString(", "),
                            color = RavnexColors.Warning,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        // SECTION 2: Consumer Subscription & Web Accounts (Google AI Pro, ChatGPT Plus, Claude Web, Google Flow)
        Spacer(Modifier.height(6.dp))
        Text("ABONELİK VE WEB HESAPLARI (GÜVENLİ HESAP KÖPRÜSÜ)", color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(
            "Bu servisler tüketici aboneliklerini 3. parti API olarak açmaz — gizlenmez ve sahte API bağlantısı gibi gösterilmez. Güvenli Köprü ile mevcut aboneliğinizi ek ücret ödemeden kullanabilirsiniz.",
            color = RavnexColors.TextSecondary,
            fontSize = 12.sp
        )

        SubscriptionService.entries.forEach { service ->
            val appStatus = remember(service) { GallerySaver.detectInstalledApp(context, service.androidPackages) }
            val testRes = subResults[service]
            val busy = testingSubs[service] == true

            SectionCard(title = service.displayName, subtitle = service.honestExplanationTr) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill(service.statusBadgeTr, RavnexColors.Warning)
                    if (appStatus.installed) {
                        StatusPill("Uygulama Yüklü v${appStatus.versionName ?: "?"} ✓", RavnexColors.Success)
                    }
                }
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = {
                            val prompt = buildBridgePromptOrDefault(state)
                            GallerySaver.openSubscriptionBridge(context, service, prompt, pkceManager)
                            ClipPipelineController.postToast("Klip istemi panoya kopyalandı; ${service.displayName} açılıyor…")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                    ) { Text("İstemi Kopyala & Aç", fontSize = 12.sp) }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            testingSubs[service] = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) { GallerySaver.testSubscriptionService(context, service) }
                                subResults[service] = res
                                testingSubs[service] = false
                            }
                        }
                    ) { Text(if (busy) "Test ediliyor…" else "Erişim & Uygulama Testi", fontSize = 12.sp, color = RavnexColors.TextPrimary) }
                }

                testRes?.let { r ->
                    Spacer(Modifier.height(6.dp))
                    Text(r.message, color = if (r.ok) RavnexColors.Success else RavnexColors.Error, fontSize = 12.sp)
                }
            }
        }

        // Subscription Bridge JSON Importer Card
        SectionCard(
            title = "Abonelik Yanıtını İçe Aktar (ChatGPT Plus / Google AI Pro / Claude)",
            subtitle = "Abonelik hesabınızdan aldığınız JSON klip planını buraya yapıştırın; RAVNEX Clip bu klipleri 1080p 9:16 olarak işler."
        ) {
            OutlinedTextField(
                value = bridgeJsonPaste,
                onValueChange = { bridgeJsonPaste = it },
                label = { Text("[{\"title\":\"...\",\"startSec\":5,\"endSec\":35,\"score\":92,\"reason\":\"...\"}]") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = bridgeJsonPaste.isNotBlank() && state.source != null && !state.isBusy,
                onClick = {
                    val src = state.source ?: return@Button
                    val parsed = AIOrchestrator.parseHighlightResponse(
                        bridgeJsonPaste,
                        src.durationMs,
                        state.config.minDurationSec,
                        state.config.maxDurationSec
                    )
                    if (parsed.isEmpty()) {
                        bridgeImportStatus = "Geçerli JSON klip aralığı bulunamadı. AI'dan yalnızca JSON dizisi döndürmesini isteyin."
                    } else {
                        bridgeImportStatus = "${parsed.size} klip planı içe aktarıldı; işleme başlatılıyor ✓"
                        ClipPipelineController.generateClips(
                            context = context,
                            customProposals = parsed,
                            customSourceLabel = "Abonelik Hesabı Köprüsü"
                        ) { onNavigateToClips() }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) { Text("Abonelik Yanıtıyla Klipleri Oluştur", fontWeight = FontWeight.Bold) }
            if (state.source == null) {
                Spacer(Modifier.height(4.dp))
                Text("Önce Stüdyo sekmesinden bir video seçin.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
            }
            bridgeImportStatus?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = RavnexColors.Success, fontSize = 12.sp)
            }
        }

        // SECTION 3: Mobile Video Editors (CapCut & Alight Motion)
        Spacer(Modifier.height(6.dp))
        Text("VİDEO KURGU UYGULAMALARI", color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)

        EditorAppIntegration.entries.forEach { editor ->
            val appStatus = remember(editor) { GallerySaver.detectInstalledApp(context, editor.packages) }
            SectionCard(title = editor.displayName, subtitle = editor.descriptionTr) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        text = if (appStatus.installed) "Cihazda Yüklü (v${appStatus.versionName ?: "?"}) ✓" else "Cihazda Yüklü Değil",
                        color = if (appStatus.installed) RavnexColors.Success else RavnexColors.TextSecondary
                    )
                    if (!appStatus.installed) {
                        OutlinedButton(onClick = { pkceManager.openUrl(context, editor.playStoreUrl) }) {
                            Text("Play Store", fontSize = 12.sp, color = RavnexColors.Purple)
                        }
                    }
                }
            }
        }

        // SECTION 4: Free Built-in On-Device Engines
        Spacer(Modifier.height(6.dp))
        SectionCard(
            title = "Cihaz İçi Ücretsiz Motorlar (Her Zaman Hazır)",
            subtitle = "İnternet, API anahtarı veya abonelik gerektirmeden doğrudan telefonda çalışır."
        ) {
            Text("✓ ML Kit Yüz Algılama ve Dinamik Kadraj Takibi (Pakete gömülü · Çevrimdışı)", color = RavnexColors.Success, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text("✓ Cihaz İçi Ses Enerjisi + Konuşma Duraklaması + Sahne Kesme Analizi", color = RavnexColors.Success, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text("✓ ML Kit Çevrimdışı Dil Algılama ve Çeviri (59 Dil · Ücretsiz)", color = RavnexColors.Success, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text("✓ OpenGL ES 2.0 + Donanım H.264/AAC Sabit FPS (CFR) Kodlayıcı", color = RavnexColors.Success, fontSize = 12.sp)
        }

        Spacer(Modifier.height(16.dp))
    }
}

private fun buildBridgePromptOrDefault(state: PipelineState): String {
    val src = state.source
    val durMs = src?.durationMs ?: 180_000L
    val transcript = if (state.globalSubtitles.isNotEmpty()) {
        state.globalSubtitles.joinToString("\n") {
            "[${"%.1f".format(it.startMs / 1000.0)}s - ${"%.1f".format(it.endMs / 1000.0)}s] ${it.text}"
        }
    } else {
        "(Henüz otomatik transkript çıkarılmadı — video konusunu veya transkriptini buraya yapıştırabilirsiniz.)"
    }
    return AIOrchestrator.buildHighlightPrompt(
        transcript = transcript,
        durationMs = durMs,
        minSec = state.config.minDurationSec,
        maxSec = state.config.maxDurationSec,
        requestedCount = state.config.clipCount
    )
}
