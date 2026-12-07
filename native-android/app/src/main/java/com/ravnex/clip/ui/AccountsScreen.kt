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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.ravnex.clip.ai.CloudRenderProvider
import com.ravnex.clip.ai.ConnectionTestResult
import com.ravnex.clip.ai.CostTier
import com.ravnex.clip.ai.EditorAppIntegration
import com.ravnex.clip.ai.OAuthPkceManager
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.StageState
import com.ravnex.clip.ai.SubscriptionService
import com.ravnex.clip.integrations.CloudEngineTestResult
import com.ravnex.clip.integrations.ExternalIntegrations
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import com.ravnex.clip.storage.GallerySaver
import com.ravnex.clip.storage.ServiceReachabilityResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * V2 Accounts, Zero-Cost AI Governance & External Integrations Screen (Sections 7, 8, 10, 11):
 *  - Master Strict Free-Only Mode switch (ON by default) protecting user from accidental paid API billing.
 *  - Per-provider Enable switch + explicit per-provider Paid Opt-In switch for PAID_API providers.
 *  - Separate 4-stage real connection testing (Key Saved / Live Catalog / Real Chat / Real WAV ASR).
 *    HTTP 402, 429, 400, 401, 403, 404 NEVER show green!
 *  - Live AI Usage & Cost Audit Log.
 *  - Consumer Subscription Bridges (Google AI Pro, ChatGPT Plus, Claude Pro, Google Flow) with full
 *    timestamped transcript copy & validated JSON import.
 *  - Transparent External Video Editors & Optional Cloud Render Engines with privacy consent toggle.
 *  - Optional encrypted YouTube Data API v3 OAuth token field.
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
    val orchestrator = remember(keyStore) {
        AIOrchestrator(keyStore, onUsageEvent = { ClipPipelineController.recordUsageEvent(it) })
    }

    var uiTick by remember { mutableIntStateOf(0) }
    var freeOnlyMode by remember(uiTick) { mutableStateOf(keyStore.isFreeOnlyMode()) }
    var externalUploadConsent by remember(uiTick) { mutableStateOf(keyStore.hasExternalUploadConsent()) }
    var primaryProvider by remember(oauthRefreshTick, uiTick) { mutableStateOf(keyStore.getPrimaryProvider()) }

    val testResults = remember { mutableStateMapOf<Provider, ConnectionTestResult>() }
    val testingProviders = remember { mutableStateMapOf<Provider, Boolean>() }

    val subResults = remember { mutableStateMapOf<SubscriptionService, ServiceReachabilityResult>() }
    val testingSubs = remember { mutableStateMapOf<SubscriptionService, Boolean>() }
    var bridgeJsonPaste by remember { mutableStateOf("") }
    var bridgeImportStatus by remember { mutableStateOf<String?>(null) }

    val cloudTestResults = remember { mutableStateMapOf<CloudRenderProvider, CloudEngineTestResult>() }
    val testingCloud = remember { mutableStateMapOf<CloudRenderProvider, Boolean>() }
    var ytTokenDraft by remember { mutableStateOf(keyStore.getYouTubeAccessToken().orEmpty()) }
    var accountsSubTab by remember { mutableIntStateOf(0) } // 0 = AI Hub & Anahtarlar, 1 = Model Merkezi, 2 = Yayın & Editörler

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.accounts_title), color = RavnexColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)

        ChoiceChipRow(
            items = listOf(0, 1, 2),
            selected = accountsSubTab,
            label = { tab ->
                when (tab) {
                    0 -> "AI Hub & Anahtarlar"
                    1 -> "Ücretsiz Model Merkezi"
                    else -> "Yayın & Editörler"
                }
            },
            onSelect = { accountsSubTab = it }
        )

        var showRavnexEcosystemDialog by remember { mutableStateOf(false) }
        val v5Status = remember(uiTick, oauthRefreshTick, showRavnexEcosystemDialog) {
            com.ravnex.clip.account.RavnexKeystoreSessionStore(context)
                .computeBackendStatus(allCloudOff = keyStore.isAllCloudOff())
        }
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.v5_account_title),
            subtitle = "Durum: ${v5Status.labelTr} · İsteğe bağlı ortak RAVNEX hesabı & çevrimdışı-öncelikli senkronizasyon"
        ) {
            Button(
                onClick = { showRavnexEcosystemDialog = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) {
                Text(com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.v5_account_open_cta), fontSize = 12.sp)
            }
        }
        if (showRavnexEcosystemDialog) {
            RavnexAccountSyncDialog(
                onDismiss = {
                    showRavnexEcosystemDialog = false
                    uiTick++
                },
                oauthRefreshTick = oauthRefreshTick
            )
        }

        if (accountsSubTab == 1) {
            FreeModelCenterPanel(state = state, keyStore = keyStore)
        }

        if (accountsSubTab == 0) {
        AiHubPolicyAndHealthCard(
            keyStore = keyStore,
            onPolicyChanged = { uiTick++ }
        )

        // ZERO-COST / SPENDING PROTECTION MASTER CONTROL
        SectionCard(
            title = "Sıfır Ek Maliyet / Ücretsiz Mod Koruması",
            subtitle = "Açıkken yalnızca ücretsiz katmanlar (Gemini, Groq, NVIDIA, OpenRouter :free/$0 ve kendi sunucunuz) kullanılır. OpenAI, Claude, DeepSeek ve Moonshot açık izniniz olmadan çağrılmaz."
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (freeOnlyMode) "Ücretsiz Mod AKTİF (Önerilen)" else "Ücretli API'lere İzin Veriliyor",
                        color = if (freeOnlyMode) RavnexColors.Success else RavnexColors.Warning,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (freeOnlyMode) "OpenRouter yalnızca pricing=0 / :free modelleri çağırır."
                        else "Dikkat: Bakiye/ücret oluşabilecek sağlayıcılar çağrılabilir.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = freeOnlyMode,
                    onCheckedChange = { on ->
                        keyStore.setFreeOnlyMode(on)
                        freeOnlyMode = on
                        uiTick++
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Success)
                )
            }
        }

        // V4.5 AI QUALITY PROFILE (LIVE /models CATALOG TASK ROUTING)
        SectionCard(
            title = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_title),
            subtitle = "Klip analizi, çeviri ve imla için canlı /models kataloğundan görev bazlı model kalitesi seçilir (sabit flash-lite kilidi yok)."
        ) {
            val activeProfile = state.config.aiQualityProfile
            val fastLbl = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_fast)
            val balLbl = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_balanced)
            val maxLbl = com.ravnex.clip.i18n.appStr(com.ravnex.clip.R.string.ai_profile_max)
            ChoiceChipRow(
                items = com.ravnex.clip.ai.AiQualityProfile.entries,
                selected = activeProfile,
                label = { p ->
                    when (p) {
                        com.ravnex.clip.ai.AiQualityProfile.FAST -> fastLbl
                        com.ravnex.clip.ai.AiQualityProfile.BALANCED -> balLbl
                        com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY -> maxLbl
                    }
                },
                onSelect = { p ->
                    keyStore.setAiQualityProfile(p)
                    ClipPipelineController.updateConfig { it.copy(aiQualityProfile = p) }
                }
            )
            Spacer(Modifier.height(6.dp))
            Text(activeProfile.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)
        }

        // SECTION 1: Direct Programmatic AI Providers
        Text("DOĞRUDAN AI BAĞLANTILARI (4 AŞAMALI GERÇEK TEST)", color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)

        Provider.entries.forEach { provider ->
            var keyText by remember(provider, oauthRefreshTick) { mutableStateOf(keyStore.get(provider).orEmpty()) }
            var customUrl by remember(provider) {
                mutableStateOf(if (provider == Provider.CUSTOM_SERVER) keyStore.getCustomBaseUrl() else provider.baseUrl)
            }
            val isConnected = keyStore.isConfigured(provider)
            val isEnabled = remember(provider, uiTick) { keyStore.isProviderEnabled(provider) }
            val isPaidAllowed = remember(provider, uiTick) { keyStore.isPaidProviderAllowed(provider) }
            val isAllowedNow = remember(provider, uiTick, oauthRefreshTick, freeOnlyMode) { keyStore.isAllowedToCall(provider) }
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
                        text = provider.costTier.labelTr,
                        color = if (provider.costTier.safeInFreeMode) RavnexColors.Success else RavnexColors.Error
                    )
                    StatusPill(
                        text = when {
                            !isConnected -> "Bağlı Değil"
                            !isEnabled -> "Devre Dışı"
                            !isAllowedNow -> "Ücretsiz Modda Kilitli"
                            viaOAuth -> "OAuth PKCE Bağlı ✓"
                            else -> "Aktif & Hazır ✓"
                        },
                        color = when {
                            isAllowedNow -> RavnexColors.Success
                            isConnected -> RavnexColors.Warning
                            else -> RavnexColors.TextSecondary
                        }
                    )
                    if (primaryProvider == provider) {
                        StatusPill("Varsayılan ★", RavnexColors.Purple)
                    }
                    if (provider.supportsAudioAsr) {
                        StatusPill("Ses → Altyazı ASR", RavnexColors.Warning)
                    }
                }

                // Per-provider enable toggle + Paid API explicit opt-in switch
                if (isConnected) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Bu sağlayıcıyı kullan", color = RavnexColors.TextPrimary, fontSize = 12.sp)
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = { on ->
                                keyStore.setProviderEnabled(provider, on)
                                uiTick++
                            }
                        )
                    }
                    if (provider.costTier == CostTier.PAID_API && freeOnlyMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Ücretli API çağrısına açık izin ver", color = RavnexColors.Warning, fontSize = 12.sp)
                            Switch(
                                checked = isPaidAllowed,
                                onCheckedChange = { on ->
                                    keyStore.setPaidProviderAllowed(provider, on)
                                    uiTick++
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Warning)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                if (provider.authMode == AuthMode.OAUTH_PKCE_AND_KEY) {
                    Button(
                        onClick = { pkceManager.startOpenRouterSignIn(context) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                    ) {
                        Text("OpenRouter Hesabıyla Tek Tıkla Giriş (OAuth PKCE)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
                                uiTick++
                                ClipPipelineController.postToast("Özel sunucu kaydedildi.")
                            } else if (keyText.isNotBlank()) {
                                keyStore.set(provider, keyText, viaOAuth = false)
                                uiTick++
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
                            uiTick++
                            testingProviders[provider] = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    orchestrator.testConnection(
                                        provider = provider,
                                        key = keyText.ifBlank { keyStore.get(provider) },
                                        customUrl = if (provider == Provider.CUSTOM_SERVER) customUrl else null,
                                        runLiveChatPing = true,
                                        runLiveAsrTest = provider.supportsAudioAsr
                                    )
                                }
                                testResults[provider] = res
                                testingProviders[provider] = false
                            }
                        }
                    ) {
                        Text(
                            if (isTesting) "Test ediliyor…"
                            else if (provider.supportsAudioAsr) "4 Aşamalı Test (Sohbet + ASR)"
                            else "Gerçek Bağlantı & Sohbet Testi",
                            fontSize = 12.sp,
                            color = RavnexColors.TextPrimary
                        )
                    }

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
                            uiTick++
                            ClipPipelineController.postToast("${provider.displayName} kaldırıldı.")
                        }) { Text("Kaldır", fontSize = 12.sp, color = RavnexColors.Error) }
                    }
                }

                // 4-Stage Color-Coded Test Report (NEVER marks 402/429/400 green!)
                result?.let { r ->
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill("1. Anahtar: ${if (r.keySaved) "Var ✓" else "Yok ✕"}", if (r.keySaved) RavnexColors.Success else RavnexColors.Error)
                        StatusPill("2. Katalog: ${r.catalog.state.labelTr}", stageColor(r.catalog.state))
                        StatusPill("3. Sohbet: ${r.chat.state.labelTr}", stageColor(r.chat.state))
                        if (provider.supportsAudioAsr) {
                            StatusPill("4. ASR: ${r.asr.state.labelTr}", stageColor(r.asr.state))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "${r.message} (${r.latencyMs} ms)",
                        color = if (r.ok) RavnexColors.Success else RavnexColors.Error,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (r.freeChatModels.isNotEmpty() && provider == Provider.OPENROUTER) {
                        Text(
                            "Doğrulanmış Ücretsiz ($0/:free) Modeller (${r.freeChatModels.size}): " +
                                r.freeChatModels.take(6).joinToString(", "),
                            color = RavnexColors.Success,
                            fontSize = 11.sp
                        )
                    } else if (r.chatModels.isNotEmpty()) {
                        Text(
                            "Canlı Modeller (${r.chatModels.size}): " + r.chatModels.take(6).joinToString(", "),
                            color = RavnexColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    if (r.whisperModels.isNotEmpty()) {
                        Text("Ses/ASR Modelleri: ${r.whisperModels.joinToString(", ")}", color = RavnexColors.Warning, fontSize = 11.sp)
                    }
                }
            }
        }

        // LIVE AI USAGE & COST AUDIT LOG
        if (state.aiUsageEvents.isNotEmpty()) {
            SectionCard(
                title = "Canlı AI Kullanım & Maliyet Denetim Kaydı (${state.aiUsageEvents.size})",
                subtitle = "Hangi görevde hangi sağlayıcı, model ve maliyet katmanının çağrıldığını şeffafça izleyin."
            ) {
                state.aiUsageEvents.take(12).forEach { ev ->
                    Text(
                        "${if (ev.success) "✓" else "✕"} [${ev.taskLabel}] ${ev.providerName} · ${ev.model} (${ev.costTier}) -> ${ev.detail}",
                        color = if (ev.success) RavnexColors.Success else RavnexColors.Error,
                        fontSize = 11.sp
                    )
                    Spacer(Modifier.height(3.dp))
                }
            }
        }

        // SECTION 2: Consumer Subscription & Web Accounts
        Spacer(Modifier.height(6.dp))
        Text("ABONELİK VE WEB HESAPLARI (MANUEL KÖPRÜ)", color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(
            "Bu servisler tüketici aboneliklerini 3. parti API olarak açmaz — parola veya çerez istenmez, sahte bağlantı gösterilmez. Gerçek zaman damgalı transkripti kopyalayıp JSON klip planını geri yükleyebilirsiniz.",
            color = RavnexColors.TextSecondary,
            fontSize = 12.sp
        )

        SubscriptionService.entries.forEach { service ->
            val appStatus = remember(service) { GallerySaver.detectInstalledApp(context, service.androidPackages) }
            val testRes = subResults[service]
            val busy = testingSubs[service] == true

            SectionCard(title = service.displayName, subtitle = service.honestExplanationTr) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill(service.statusBadgeTr, RavnexColors.Warning)
                    if (appStatus.installed) {
                        StatusPill("Uygulama Yüklü v${appStatus.versionName ?: "?"} ✓", RavnexColors.Success)
                    }
                }
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            val prompt = buildBridgePromptOrDefault(state)
                            GallerySaver.openSubscriptionBridge(context, service, prompt, pkceManager)
                            ClipPipelineController.postToast("Zaman damgalı istem panoya kopyalandı; ${service.displayName} açılıyor…")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                    ) { Text("Transkript İstemi Kopyala & Aç", fontSize = 12.sp) }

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
                    ) { Text(if (busy) "Test ediliyor…" else "Erişim Testi", fontSize = 12.sp, color = RavnexColors.TextPrimary) }
                }

                testRes?.let { r ->
                    Spacer(Modifier.height(6.dp))
                    Text(r.message, color = if (r.ok) RavnexColors.Success else RavnexColors.Error, fontSize = 12.sp)
                }
            }
        }

        SectionCard(
            title = "Abonelik Yanıtını İçe Aktar (JSON Klip Planı)",
            subtitle = "Google AI Pro / ChatGPT Plus / Claude'dan aldığınız JSON klip planını buraya yapıştırın."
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
                        bridgeImportStatus = "Geçerli JSON klip aralığı bulunamadı. Yalnızca JSON dizisi yapıştırın."
                    } else {
                        bridgeImportStatus = "${parsed.size} klip planı doğrulandı; işleme başlatılıyor ✓"
                        ClipPipelineController.generateClips(
                            context = context,
                            customProposals = parsed,
                            customSourceLabel = "Manuel Abonelik Köprüsü"
                        ) { onNavigateToClips() }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) { Text("Abonelik Planıyla Klipleri Oluştur", fontWeight = FontWeight.Bold) }
            bridgeImportStatus?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = RavnexColors.Success, fontSize = 12.sp)
            }
        }
        } // end accountsSubTab == 0

        if (accountsSubTab == 2) {
        var showPublishQueue by remember { mutableStateOf(false) }
        if (showPublishQueue) {
            SocialPublishQueueDialog(onDismiss = { showPublishQueue = false })
        }
        SectionCard(
            title = "RAVNEX Sosyal · Yayın Kuyruğu, Yetenek Matrisi & Analitik",
            subtitle = "Onaylı zamanlama kuyruğu, çift paylaşım koruması, 2026 platform resmi API durumu ve yetkili YouTube istatistikleri."
        ) {
            Button(
                onClick = { showPublishQueue = true },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
            ) { Text("Yayın Kuyruğu & Analitik Merkezini Aç", fontWeight = FontWeight.Bold) }
        }

        SectionCard(
            title = "3. Parti Editör & Tasarım Entegrasyonları (L1 / L2 / L3)",
            subtitle = "CapCut, Alight Motion, VN, Node Video, Photoshop Express, Canva ve Adobe Express için dürüst entegrasyon düzeyi."
        ) {
            com.ravnex.clip.integrations.EditorIntegrationRegistry.allApps.forEach { app ->
                val inst = remember(app.id) { GallerySaver.detectInstalledApp(context, app.packages) }
                Text(
                    "${app.displayName} [${app.level.code}] · ${if (inst.installed) "Yüklü ✓" else "Yüklü değil"}",
                    color = RavnexColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(app.honestStatusTr, color = RavnexColors.TextSecondary, fontSize = 10.sp)
                Spacer(Modifier.height(5.dp))
            }
        }

        // SECTION 3: External Video Editors & Optional Cloud Render Engines (Section 7)
        Spacer(Modifier.height(6.dp))
        Text("HARİCİ VİDEO EDİTÖRLERİ & OPSİYONEL BULUT MOTORLARI", color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)

        SectionCard(
            title = "Harici Dosya Paylaşımı / Gizlilik İzni",
            subtitle = "Yerel RAVNEX GPU motoru videonuzu HİÇBİR sunucuya göndermez. Kendi bulut sunucunuzu veya Shotstack/JSON2Video gibi opsiyonel motorları kullanmak için bu izni açmalısınız."
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Harici bulut motoruna video yükleme onayı", color = RavnexColors.TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(
                    checked = externalUploadConsent,
                    onCheckedChange = { on ->
                        keyStore.setExternalUploadConsent(on)
                        externalUploadConsent = on
                        uiTick++
                    }
                )
            }
        }

        CloudRenderProvider.entries.forEach { cloud ->
            var urlText by remember(cloud) { mutableStateOf(keyStore.getCloudEndpoint(cloud)) }
            var keyText by remember(cloud) { mutableStateOf(keyStore.getCloudApiKey(cloud).orEmpty()) }
            val cRes = cloudTestResults[cloud]
            val cBusy = testingCloud[cloud] == true

            SectionCard(title = cloud.displayName, subtitle = cloud.pricingDisclosureTr) {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    label = { Text("Endpoint URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (cloud != CloudRenderProvider.SELF_HOSTED_RAVNEX) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = keyText,
                        onValueChange = { keyText = it },
                        label = { Text("API Anahtarı") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            keyStore.setCloudEndpoint(cloud, urlText)
                            keyStore.setCloudApiKey(cloud, keyText)
                            ClipPipelineController.postToast("${cloud.displayName} ayarları kaydedildi ✓")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) { Text("Kaydet", fontSize = 12.sp) }
                    OutlinedButton(
                        enabled = !cBusy,
                        onClick = {
                            keyStore.setCloudEndpoint(cloud, urlText)
                            keyStore.setCloudApiKey(cloud, keyText)
                            testingCloud[cloud] = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    ExternalIntegrations.testCloudRenderProvider(keyStore, cloud)
                                }
                                cloudTestResults[cloud] = res
                                testingCloud[cloud] = false
                            }
                        }
                    ) { Text(if (cBusy) "Test ediliyor…" else "Bağlantı Testi", fontSize = 12.sp, color = RavnexColors.TextPrimary) }
                }
                cRes?.let { r ->
                    Spacer(Modifier.height(6.dp))
                    Text(r.messageTr, color = if (r.ok) RavnexColors.Success else RavnexColors.Error, fontSize = 11.sp)
                }
            }
        }

        EditorAppIntegration.entries.forEach { editor ->
            val appStatus = remember(editor) { GallerySaver.detectInstalledApp(context, editor.packages) }
            SectionCard(
                title = editor.displayName,
                subtitle = "${editor.officialSupportNoteTr}\n${editor.descriptionTr}"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        text = if (appStatus.installed) "Cihazda Yüklü (v${appStatus.versionName ?: "?"}) ✓" else "Yüklü Değil",
                        color = if (appStatus.installed) RavnexColors.Success else RavnexColors.TextSecondary
                    )
                    if (!appStatus.installed) {
                        OutlinedButton(onClick = { ExternalIntegrations.openPlayStoreOrWeb(context, editor) }) {
                            Text("Play Store / Web", fontSize = 12.sp, color = RavnexColors.Purple)
                        }
                    }
                }
            }
        }

        // SECTION 4: Optional YouTube Data API v3 OAuth Access Token (Section 8)
        SectionCard(
            title = "YouTube Data API v3 Belirteci (Opsiyonel Doğrudan Yükleme)",
            subtitle = "Zorunlu değildir — Tek Dokunuş Paylaşım Paketi belirteç olmadan çalışır. Doğrudan API yüklemesi için youtube.upload yetkili OAuth Access Token girebilirsiniz (cihazda şifrelenir)."
        ) {
            OutlinedTextField(
                value = ytTokenDraft,
                onValueChange = { ytTokenDraft = it },
                label = { Text("Google OAuth Access Token (youtube.upload)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        keyStore.setYouTubeAccessToken(ytTokenDraft)
                        ClipPipelineController.postToast("YouTube erişim belirteci kaydedildi ✓")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                ) { Text("Belirteci Kaydet", fontSize = 12.sp) }
                if (ytTokenDraft.isNotBlank()) {
                    OutlinedButton(onClick = {
                        ytTokenDraft = ""
                        keyStore.setYouTubeAccessToken("")
                        ClipPipelineController.postToast("YouTube belirteci temizlendi.")
                    }) { Text("Temizle", fontSize = 12.sp, color = RavnexColors.Error) }
                }
            }
        }
        } // end accountsSubTab == 2

        Spacer(Modifier.height(16.dp))
    }
}

private fun stageColor(state: StageState): Color = when (state) {
    StageState.PASSED -> RavnexColors.Success
    StageState.RATE_LIMITED, StageState.PAID_BLOCKED -> RavnexColors.Warning
    StageState.NO_BALANCE, StageState.FAILED -> RavnexColors.Error
    StageState.NOT_SUPPORTED, StageState.NOT_TESTED -> RavnexColors.TextSecondary
}

private fun buildBridgePromptOrDefault(state: PipelineState): String {
    val src = state.source
    val durMs = src?.durationMs ?: 180_000L
    val transcript = if (state.globalSubtitles.isNotEmpty()) {
        state.globalSubtitles.joinToString("\n") {
            "[${"%.1f".format(it.startMs / 1000.0)}s - ${"%.1f".format(it.endMs / 1000.0)}s] ${it.text}"
        }
    } else {
        "(Henüz otomatik transkript çıkarılmadı — önce Stüdyo'da transkript çıkarın veya metninizi buraya yapıştırın.)"
    }
    return AIOrchestrator.buildHighlightPrompt(
        transcript = transcript,
        durationMs = durMs,
        minSec = state.config.minDurationSec,
        maxSec = state.config.maxDurationSec,
        requestedCount = state.config.clipCount
    )
}
