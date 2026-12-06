package com.ravnex.clip.ui

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.ModelHealthRegistry
import com.ravnex.clip.ai.hub.AiExecutionPolicy
import com.ravnex.clip.ai.hub.AiHubRouter
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.modelcenter.LocalModelInstallState
import com.ravnex.clip.modelcenter.LocalModelRuntime
import com.ravnex.clip.modelcenter.ModelCenterCatalog
import com.ravnex.clip.modelcenter.ModelDownloadManager
import com.ravnex.clip.modelcenter.ModelRamGuard
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.pipeline.PipelineState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * V4.9+ RAVNEX AI Hub Policy, Granular Upload Consent Matrix, Model Health Circuit Breaker & Routing Telemetry (§06, §17).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiHubPolicyAndHealthCard(
    keyStore: ApiKeyStore,
    onPolicyChanged: () -> Unit
) {
    var refreshTick by remember { mutableIntStateOf(0) }
    var execPolicy by remember(refreshTick) { mutableStateOf(keyStore.getAiExecutionPolicy()) }
    var consent by remember(refreshTick) { mutableStateOf(keyStore.getDataUploadConsent()) }
    val incidents = remember(refreshTick) { ModelHealthRegistry.global.activeIncidents() }
    val telemetry = remember(refreshTick) { AiHubRouter.recentTelemetry().take(8) }

    SectionCard(
        title = "RAVNEX AI Hub · Çalışma Politikası & Veri İzinleri",
        subtitle = "Hangi görevlerin cihaz içi / ücretsiz bulutta çalışacağını ve hangi veri türlerinin buluta çıkabileceğini tek yerden yönetin."
    ) {
        ChoiceChipRow(
            items = AiExecutionPolicy.entries,
            selected = execPolicy,
            label = { it.labelTr },
            onSelect = { p ->
                keyStore.setAiExecutionPolicy(p)
                execPolicy = p
                ClipPipelineController.updateConfig { it.copy(aiExecutionPolicyId = p.id) }
                refreshTick++
                onPolicyChanged()
            }
        )
        Spacer(Modifier.height(4.dp))
        Text(execPolicy.descTr, color = RavnexColors.TextSecondary, fontSize = 11.sp)

        Spacer(Modifier.height(10.dp))
        Text("Veri Yükleme İzin Matrisi (Her biri bağımsız kapatılabilir):", color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))

        ConsentToggleRow(
            title = "Bulut Ses / ASR Yükleme",
            subtitle = "Groq Whisper / Gemini ASR ses parçaları",
            checked = consent.allowCloudAsrAudioUpload,
            onCheckedChange = { v ->
                consent = consent.copy(allowCloudAsrAudioUpload = v)
                keyStore.setDataUploadConsent(consent)
            }
        )
        ConsentToggleRow(
            title = "Aday Video Segment Yükleme (Gemini Files)",
            subtitle = "Yalnızca analiz için; işlem bitince otomatik silinir",
            checked = consent.allowCloudVideoCandidateUpload,
            onCheckedChange = { v ->
                consent = consent.copy(allowCloudVideoCandidateUpload = v)
                keyStore.setDataUploadConsent(consent)
            }
        )
        ConsentToggleRow(
            title = "Metin / Transkript / SEO Bulut Gönderimi",
            subtitle = "Klip seçimi, imla düzeltme, çeviri ve SEO metinleri",
            checked = consent.allowCloudTextAndSeoUpload,
            onCheckedChange = { v ->
                consent = consent.copy(allowCloudTextAndSeoUpload = v)
                keyStore.setDataUploadConsent(consent)
            }
        )
        ConsentToggleRow(
            title = "Harici Bulut Render Yükleme (Varsayılan KAPALI)",
            subtitle = "Shotstack / JSON2Video / Kendi Sunucun medya gönderimi",
            checked = consent.allowExternalCloudRenderUpload,
            onCheckedChange = { v ->
                consent = consent.copy(allowExternalCloudRenderUpload = v)
                keyStore.setDataUploadConsent(consent)
            }
        )
        ConsentToggleRow(
            title = "Tasarım & Sosyal Platform Bulut Yükleme (Varsayılan KAPALI)",
            subtitle = "Yetkili sosyal yayın / harici tasarım API yüklemeleri",
            checked = consent.allowDesignAndSocialCloudUpload,
            onCheckedChange = { v ->
                consent = consent.copy(allowDesignAndSocialCloudUpload = v)
                keyStore.setDataUploadConsent(consent)
            }
        )

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Model Sağlık & 404/429 Devre Kesici (${incidents.size} aktif kayıt)",
                color = if (incidents.isEmpty()) RavnexColors.Success else RavnexColors.Warning,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            OutlinedButton(
                onClick = {
                    ModelHealthRegistry.global.clearAll()
                    refreshTick++
                    ClipPipelineController.postToast("Model sağlık engelleri sıfırlandı ✓")
                }
            ) { Text("Sıfırla", fontSize = 11.sp) }
        }
        if (incidents.isEmpty()) {
            Text("Aktif 404/429/401 model engeli yok.", color = RavnexColors.TextSecondary, fontSize = 11.sp)
        } else {
            incidents.take(5).forEach { inc ->
                val remSec = ((inc.cooldownUntilMs - System.currentTimeMillis()).coerceAtLeast(0L) / 1000L)
                Text(
                    "• ${inc.provider.displayName} · ${inc.model}: ${inc.state.labelTr} (${remSec}sn)",
                    color = RavnexColors.Warning,
                    fontSize = 11.sp
                )
            }
        }

        if (telemetry.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Son AI Hub Yönlendirmeleri:", color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            telemetry.take(5).forEach { rec ->
                val okMark = if (rec.success) "✓" else "✕"
                Text(
                    "$okMark [${rec.task.name}] ${rec.mode.labelTr} · ${rec.providerId}/${rec.model} (${rec.latencyMs}ms) — ${rec.dataUploadedTr}",
                    color = if (rec.success) RavnexColors.TextSecondary else RavnexColors.Warning,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun ConsentToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = RavnexColors.TextSecondary, fontSize = 10.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
        )
    }
}

/**
 * V4.9+ Honest Free & Open-Source Local Model Center (§07, §08).
 * Supports real resumable SHA-256 ONNX download/delete, real ML Kit offline translation pack install/delete,
 * live Android AICore PackageManager capability probe, RAM coexistence guard, and strictly truthful BLOCKED states.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FreeModelCenterPanel(
    state: PipelineState,
    keyStore: ApiKeyStore
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storageDir = remember(context) { ModelCenterCatalog.modelStorageDir(context) }
    val downloadManager = remember(context) { ModelDownloadManager.forContext(context) }

    var tick by remember { mutableIntStateOf(0) }
    var wifiOnly by remember(tick) { mutableStateOf(keyStore.isModelDownloadWifiOnly()) }
    val aiCoreReport = remember(context, tick) { ModelCenterCatalog.probeAndroidAiCore(context) }
    var genAiProbe by remember { mutableStateOf<com.ravnex.clip.modelcenter.MlKitGenAiProbeResult?>(null) }
    var genAiBusyNote by remember { mutableStateOf<String?>(null) }
    var vadSelfTestNote by remember { mutableStateOf<String?>(null) }
    val whisperJniReady = remember(tick) { com.ravnex.clip.modelcenter.LocalWhisperNative.isAvailable() }
    val whisperJniSummary = remember(tick) { com.ravnex.clip.modelcenter.LocalWhisperNative.statusSummaryTr() }
    val downloadingProgress = remember { mutableStateMapOf<String, Float>() }
    val cancelFlags = remember { mutableMapOf<String, AtomicBoolean>() }
    var mlKitInstalledLangs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var mlKitBusyLang by remember { mutableStateOf<String?>(null) }

    val availRamMb = remember(context, tick) {
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            (mi.availMem / (1024L * 1024L)).toInt()
        }.getOrDefault(4096)
    }

    LaunchedEffect(tick) {
        val downloaded = withContext(Dispatchers.IO) {
            runCatching {
                RemoteModelManager.getInstance()
                    .getDownloadedModels(TranslateRemoteModel::class.java)
                    .await()
                    .map { it.language }
                    .toSet()
            }.getOrDefault(emptySet())
        }
        mlKitInstalledLangs = downloaded
        genAiProbe = runCatching { com.ravnex.clip.modelcenter.MlKitGenAiEngine.probeCapabilities(context) }.getOrNull()
    }

    val downloadedBytes = remember(tick) { downloadManager.totalDownloadedBytes() }
    val downloadedMbStr = "%.1f MB".format(downloadedBytes / (1024f * 1024f))

    SectionCard(
        title = "Ücretsiz & Açık Kaynak Yerel Model Merkezi",
        subtitle = "API anahtarı gerekmeden cihaz içi çalışan whisper.cpp JNI, Silero VAD v5 ONNX, LR-ASD ONNX, ML Kit GenAI ve çevrimdışı çeviri paketleri."
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusPill(
                if (whisperJniReady) "whisper.cpp JNI Hazır ✓" else "whisper.cpp JNI Yok",
                if (whisperJniReady) RavnexColors.Success else RavnexColors.Warning
            )
            StatusPill("İndirilen: $downloadedMbStr", RavnexColors.Purple)
            StatusPill("Boş RAM: ~${availRamMb} MB", RavnexColors.TextSecondary)
        }
        Spacer(Modifier.height(4.dp))
        Text(whisperJniSummary, color = RavnexColors.TextSecondary, fontSize = 10.sp)
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Yalnızca Wi-Fi ile Model İndir", color = RavnexColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("Mobil veri koruma kilidi · SHA-256 doğrulama + kaldığı yerden devam", color = RavnexColors.TextSecondary, fontSize = 11.sp)
            }
            Switch(
                checked = wifiOnly,
                onCheckedChange = { v ->
                    wifiOnly = v
                    keyStore.setModelDownloadWifiOnly(v)
                },
                colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Success)
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { tick++ }) { Text("Durumu Yenile", fontSize = 11.sp) }
            OutlinedButton(
                onClick = {
                    val count = downloadManager.clearAllDownloadedModels()
                    tick++
                    ClipPipelineController.postToast("İndirilen isteğe bağlı modeller sıfırlandı ($count dosya silindi) ✓")
                }
            ) { Text("İndirilenleri Temizle", fontSize = 11.sp, color = RavnexColors.Warning) }
        }
    }

    // Individual Model Cards with Honest 6-State Lifecycle Badges
    ModelCenterCatalog.entries.forEach { spec ->
        val installState = ModelCenterCatalog.installState(spec, storageDir, aiCoreReport)
        val lifecycle = ModelCenterCatalog.resolveLifecycleStage(spec, storageDir, aiCoreReport, genAiProbe)
        val ramDecision = ModelRamGuard.evaluate(
            spec = spec,
            availableRamMb = availRamMb,
            targetResolution = state.config.resolution,
            targetFps = state.config.fps
        )
        val progress = downloadingProgress[spec.id]
        val savedSha = remember(spec.id, tick) { downloadManager.savedSha256For(spec) }

        SectionCard(
            title = spec.name,
            subtitle = "${spec.category.labelTr} · Lisans: ${spec.license} · Sürüm: ${spec.version} · ~${"%.1f".format(spec.sizeMb)} MB · ~${spec.estRamMb} MB RAM"
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val badgeColor = when (lifecycle) {
                    com.ravnex.clip.modelcenter.ModelLifecycleStage.INFERENCE_VERIFIED,
                    com.ravnex.clip.modelcenter.ModelLifecycleStage.RUNTIME_READY -> RavnexColors.Success
                    com.ravnex.clip.modelcenter.ModelLifecycleStage.DOWNLOADED_VERIFIED -> RavnexColors.Purple
                    com.ravnex.clip.modelcenter.ModelLifecycleStage.NOT_INSTALLED -> RavnexColors.Accent
                    com.ravnex.clip.modelcenter.ModelLifecycleStage.DEVICE_TEST_PENDING -> RavnexColors.Warning
                    com.ravnex.clip.modelcenter.ModelLifecycleStage.BLOCKED_EXTERNAL -> RavnexColors.TextSecondary
                }
                StatusPill(lifecycle.labelTr, badgeColor)
                StatusPill(installState.labelTr, RavnexColors.Purple)
                if (!spec.canCoexistWith4kRender) {
                    StatusPill("4K Render Öncesi Boşaltılır", RavnexColors.Warning)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(spec.taskSummaryTr, color = RavnexColors.TextPrimary, fontSize = 12.sp)
            Text("Doğrulama: ${spec.deviceTestStatusTr}", color = RavnexColors.TextSecondary, fontSize = 11.sp)
            Text("RAM Koruması: ${ramDecision.reasonTr}", color = RavnexColors.TextSecondary, fontSize = 10.sp)

            if (spec.id == "android_aicore_gemini_nano") {
                Spacer(Modifier.height(4.dp))
                Text("${aiCoreReport.statusLabelTr}: ${aiCoreReport.detailTr}", color = RavnexColors.Accent, fontSize = 11.sp)
                genAiProbe?.let { gp ->
                    Text("ML Kit GenAI Canlı Sorgu: ${gp.summaryTr}", color = if (gp.anyAvailable) RavnexColors.Success else RavnexColors.Warning, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(gp.detailTr, color = RavnexColors.TextSecondary, fontSize = 10.sp)
                }
                genAiBusyNote?.let { note ->
                    Text(note, color = RavnexColors.Purple, fontSize = 11.sp)
                }
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                genAiBusyNote = "ML Kit GenAI yetenekleri sorgulanıyor…"
                                genAiProbe = com.ravnex.clip.modelcenter.MlKitGenAiEngine.probeCapabilities(context)
                                genAiBusyNote = null
                                tick++
                            }
                        }
                    ) { Text("Canlı Sorgula", fontSize = 11.sp) }
                    if (genAiProbe?.anyDownloadable == true) {
                        Button(
                            onClick = {
                                scope.launch {
                                    genAiBusyNote = "ML Kit GenAI modeli indiriliyor…"
                                    val (_, msg) = com.ravnex.clip.modelcenter.MlKitGenAiEngine.downloadPromptModel { st -> genAiBusyNote = st }
                                    genAiBusyNote = msg
                                    genAiProbe = com.ravnex.clip.modelcenter.MlKitGenAiEngine.probeCapabilities(context)
                                    ClipPipelineController.postToast(msg)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                        ) { Text("Gemini Nano İndir", fontSize = 11.sp) }
                    }
                    if (genAiProbe?.anyAvailable == true) {
                        Button(
                            onClick = {
                                scope.launch {
                                    genAiBusyNote = "Cihaz içi test çıkarımı çalışıyor…"
                                    val out = com.ravnex.clip.modelcenter.MlKitGenAiEngine.runOnDevicePrompt("Reply with one short confirmation word: OK")
                                    genAiBusyNote = if (out.ok) "Gerçek Çıkarım ✓ (${out.modelName}): ${out.text.take(60)}" else "Test Hatası: ${out.errorDetail}"
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Success)
                        ) { Text("Gerçek Çıkarım Testi", fontSize = 11.sp, color = Color.Black) }
                    }
                }
            }

            if (spec.id == "silero_vad_v5_onnx" && installState == LocalModelInstallState.INSTALLED_DOWNLOADED) {
                vadSelfTestNote?.let { note ->
                    Spacer(Modifier.height(4.dp))
                    Text(note, color = RavnexColors.Success, fontSize = 11.sp)
                }
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            vadSelfTestNote = "Silero ONNX çıkarım testi çalışıyor…"
                            val msg = withContext(Dispatchers.IO) {
                                val f = ModelCenterCatalog.resolvedFileFor(storageDir, spec)
                                val samplePcm = ShortArray(16_000 * 2) { i ->
                                    if (i in 4000..24000) (11000.0 * kotlin.math.sin(2.0 * kotlin.math.PI * 340.0 * i / 16000.0)).toInt().toShort() else 0
                                }
                                val res = com.ravnex.clip.modelcenter.OnDeviceAudioVad.detectSpeechSegmentsWithEngine(samplePcm, sileroModelFile = f)
                                if (res.usedOnnx) "Gerçek ONNX Testi ✓ (${res.backendTag} · ${res.onnxFramesEvaluated} kare değerlendirildi)"
                                else "Yedek: ${res.backendTag} (${res.fallbackNoteTr.orEmpty()})"
                            }
                            vadSelfTestNote = msg
                        }
                    }
                ) { Text("Silero ONNX Çıkarım Testi", fontSize = 11.sp, color = RavnexColors.Success) }
            }

            spec.honestLimitationTr?.let { lim ->
                Spacer(Modifier.height(4.dp))
                Text("Dürüst Not: $lim", color = RavnexColors.Warning, fontSize = 11.sp)
            }
            if (!savedSha.isNullOrBlank()) {
                Text("SHA-256 ✓: ${savedSha.take(20)}…", color = RavnexColors.Success, fontSize = 10.sp)
            }

            val isDirectDownload = spec.runtime == LocalModelRuntime.DOWNLOADABLE_ONNX ||
                spec.runtime == LocalModelRuntime.DOWNLOADABLE_GGML_JNI

            if (progress != null) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("İndiriliyor… %${(progress * 100).toInt()}", color = RavnexColors.Accent, fontSize = 11.sp)
                    OutlinedButton(onClick = { cancelFlags[spec.id]?.set(true) }) {
                        Text("Duraklat", fontSize = 11.sp)
                    }
                }
            } else if (isDirectDownload) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (installState != LocalModelInstallState.INSTALLED_DOWNLOADED) {
                        Button(
                            onClick = {
                                val flag = AtomicBoolean(false)
                                cancelFlags[spec.id] = flag
                                downloadingProgress[spec.id] = 0.02f
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        downloadManager.download(
                                            spec = spec,
                                            wifiOnly = wifiOnly,
                                            isCancelled = { flag.get() },
                                            onProgress = { cur, tot ->
                                                val frac = if (tot > 0L) (cur.toFloat() / tot.toFloat()).coerceIn(0f, 1f) else 0.5f
                                                downloadingProgress[spec.id] = frac
                                            }
                                        )
                                    }
                                    downloadingProgress.remove(spec.id)
                                    cancelFlags.remove(spec.id)
                                    tick++
                                    ClipPipelineController.postToast(res.messageTr)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                        ) { Text("İndir (${"%.1f".format(spec.sizeMb)} MB)", fontSize = 11.sp) }
                    } else {
                        OutlinedButton(
                            onClick = {
                                downloadManager.deleteModel(spec)
                                tick++
                                ClipPipelineController.postToast("${spec.name} cihazdan silindi ✓")
                            }
                        ) { Text("Modeli Sil", fontSize = 11.sp, color = RavnexColors.Warning) }
                    }
                }
            } else if (spec.runtime == LocalModelRuntime.ML_KIT_DOWNLOADABLE_PACK) {
                Spacer(Modifier.height(8.dp))
                Text("Çevrimdışı Dil Paketleri (Dokunarak İndir / Sil):", color = RavnexColors.TextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                val supportedPacks = listOf(
                    TranslateLanguage.TURKISH to "TR",
                    TranslateLanguage.ENGLISH to "EN",
                    TranslateLanguage.GERMAN to "DE",
                    TranslateLanguage.FRENCH to "FR",
                    TranslateLanguage.SPANISH to "ES",
                    TranslateLanguage.ITALIAN to "IT",
                    TranslateLanguage.RUSSIAN to "RU",
                    TranslateLanguage.ARABIC to "AR",
                    TranslateLanguage.JAPANESE to "JA",
                    TranslateLanguage.KOREAN to "KO",
                    TranslateLanguage.CHINESE to "ZH"
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    supportedPacks.forEach { (code, tag) ->
                        val installed = code in mlKitInstalledLangs
                        val busy = mlKitBusyLang == code
                        OutlinedButton(
                            enabled = mlKitBusyLang == null,
                            onClick = {
                                mlKitBusyLang = code
                                scope.launch {
                                    val msg = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val mgr = RemoteModelManager.getInstance()
                                            val model = TranslateRemoteModel.Builder(code).build()
                                            if (installed) {
                                                mgr.deleteDownloadedModel(model).await()
                                                "$tag çevrimdışı çeviri paketi silindi ✓"
                                            } else {
                                                val cond = DownloadConditions.Builder().apply {
                                                    if (wifiOnly) requireWifi()
                                                }.build()
                                                mgr.download(model, cond).await()
                                                "$tag çevrimdışı çeviri paketi indirildi ✓"
                                            }
                                        }.getOrElse { "Dil paketi hatası: ${it.message}" }
                                    }
                                    mlKitBusyLang = null
                                    tick++
                                    ClipPipelineController.postToast(msg)
                                }
                            }
                        ) {
                            Text(
                                when {
                                    busy -> "$tag…"
                                    installed -> "$tag ✓ (Sil)"
                                    else -> "$tag İndir"
                                },
                                fontSize = 11.sp,
                                color = if (installed) RavnexColors.Success else RavnexColors.TextPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}
