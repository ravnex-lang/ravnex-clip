package com.ravnex.clip

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.OAuthPkceManager
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.ui.AccountsScreen
import com.ravnex.clip.ui.ClipsScreen
import com.ravnex.clip.ui.RavnexColors
import com.ravnex.clip.ui.RavnexTheme
import com.ravnex.clip.ui.SettingsScreen
import com.ravnex.clip.ui.StudioScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : ComponentActivity() {

    private var activeTab by mutableIntStateOf(0)
    private var oauthRefreshTick by mutableIntStateOf(0)

    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ClipPipelineController.loadSourceVideo(this, uri)
        }
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Notification / media permissions are best-effort; OpenDocument SAF & MediaStore work without upfront prompts.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ClipPipelineController.initIfNeeded(applicationContext)
        handleIncomingIntent(intent)

        setContent {
            RavnexTheme {
                val state by ClipPipelineController.state.collectAsState()

                LaunchedEffect(state.toastMessage) {
                    state.toastMessage?.let { msg ->
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                        ClipPipelineController.consumeToast()
                    }
                }

                Scaffold(
                    containerColor = RavnexColors.Background,
                    bottomBar = {
                        NavigationBar(containerColor = RavnexColors.Surface) {
                            val totalClips = state.clips.size
                            val tabs = listOf(
                                Triple("Stüdyo", Icons.Rounded.PlayArrow, 0),
                                Triple("Klipler ($totalClips)", Icons.AutoMirrored.Rounded.List, 1),
                                Triple("Hesaplar", Icons.Rounded.AccountCircle, 2),
                                Triple("Ayarlar", Icons.Rounded.Settings, 3)
                            )
                            tabs.forEach { (label, icon, idx) ->
                                NavigationBarItem(
                                    selected = activeTab == idx,
                                    onClick = { activeTab = idx },
                                    icon = { Icon(icon, contentDescription = label) },
                                    label = { Text(label, fontSize = 11.sp) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = Color.White,
                                        selectedTextColor = RavnexColors.Accent,
                                        indicatorColor = RavnexColors.Accent,
                                        unselectedIconColor = RavnexColors.TextSecondary,
                                        unselectedTextColor = RavnexColors.TextSecondary
                                    )
                                )
                            }
                        }
                    }
                ) { padding ->
                    Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                        when (activeTab) {
                            0 -> StudioScreen(
                                state = state,
                                onPickVideo = {
                                    requestNotificationPermissionIfNeeded()
                                    pickVideoLauncher.launch(arrayOf("video/*"))
                                },
                                onOpenAccounts = { activeTab = 2 },
                                onNavigateToClips = { activeTab = 1 }
                            )
                            1 -> ClipsScreen(
                                state = state,
                                onGoToStudio = { activeTab = 0 }
                            )
                            2 -> AccountsScreen(
                                state = state,
                                oauthRefreshTick = oauthRefreshTick,
                                onNavigateToClips = { activeTab = 1 }
                            )
                            3 -> SettingsScreen()
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return

        // 1. OpenRouter OAuth 2.0 PKCE callback: ravnexclip://oauth/openrouter?code=...
        val data: Uri? = intent.data
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == "ravnexclip" && data.host == "oauth") {
            val code = data.getQueryParameter("code")
            if (!code.isNullOrBlank()) {
                activeTab = 2
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { OAuthPkceManager(ApiKeyStore(applicationContext)).exchangeOpenRouterCode(code) }
                    }
                    result.onSuccess {
                        oauthRefreshTick++
                        ClipPipelineController.postToast("OpenRouter hesabınız OAuth PKCE ile bağlandı ✓")
                    }.onFailure { e ->
                        ClipPipelineController.postToast("OpenRouter girişi başarısız: ${e.message}")
                    }
                }
            }
            return
        }

        // 2. Direct video share from Android Gallery into RAVNEX Clip
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("video/") == true) {
            val sharedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (sharedUri != null) {
                activeTab = 0
                ClipPipelineController.loadSourceVideo(this, sharedUri)
            }
            return
        }

        // 3. Automated debug-only V2 E2E verification hook (multi-clip, FPS, dynamic/split-screen crop,
        //    Turkish 2-line pixel-wrapped subtitles, SEO & cover JPG, short-source warning, and re-generation!)
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable && (intent.getBooleanExtra("ravnex_local_smoke", false) || intent.getBooleanExtra("ravnex_e2e_test", false))) {
            runAutomatedEmulatorE2e(intent)
        }
    }

    private fun runAutomatedEmulatorE2e(intent: Intent) {
        val fixtureName = intent.getStringExtra("fixture_name") ?: "ravnex-fixture.mp4"
        val candidates = listOf(
            File(filesDir, "e2e/$fixtureName"),
            File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), fixtureName)
        )
        val fixture = candidates.firstOrNull { it.isFile } ?: return

        val targetFps = FpsOption.fromInt(intent.getIntExtra("target_fps", 30))
        val clipCount = intent.getIntExtra("clip_count", 3).coerceIn(1, 6)
        val minSec = intent.getIntExtra("min_sec", 10).coerceIn(3, 60)
        val maxSec = intent.getIntExtra("max_sec", 24).coerceIn(minSec, 120)
        val withTurkishSubtitles = intent.getBooleanExtra("with_subtitles", true)
        val cropModeName = intent.getStringExtra("crop_mode") ?: CropMode.SMART_AUTO.name
        val cropMode = runCatching { CropMode.valueOf(cropModeName) }.getOrDefault(CropMode.SMART_AUTO)
        val excludePrev = intent.getBooleanExtra("exclude_previous", true)
        val runSecondPass = intent.getBooleanExtra("run_second_pass", false)
        val reportName = intent.getStringExtra("report_name") ?: "e2e_result.json"

        ClipPipelineController.updateConfig {
            it.copy(
                resolution = ResolutionPreset.FHD_1080P,
                fps = targetFps,
                qualityProfile = QualityProfile.HIGH,
                clipCount = clipCount,
                minDurationSec = minSec,
                maxDurationSec = maxSec,
                excludePreviousClips = excludePrev,
                cropMode = cropMode,
                generateSeoAndCover = true,
                subtitleStyle = it.subtitleStyle
                    .withPreset(SubtitlePreset.HORMOZI_YELLOW)
                    .copy(enabled = withTurkishSubtitles, position = SubtitlePosition.BOTTOM, maxLines = 2)
            )
        }

        lifecycleScope.launch {
            ClipPipelineController.loadSourceVideo(this@MainActivity, Uri.fromFile(fixture))
            for (i in 0 until 80) {
                val st = ClipPipelineController.state.value
                if (!st.isBusy && st.source != null) break
                delay(200)
            }
            val src = ClipPipelineController.state.value.source ?: return@launch
            val testSubtitles = if (withTurkishSubtitles) {
                buildList {
                    var t = 0L
                    val phrases = listOf(
                        "RAVNEX Clip V2 gerçek piksel ölçümüyle tam ortalı Türkçe altyazı üretir.",
                        "Uzun videoların tamamı kesilmeden analiz edilip anlamlı kliplere ayrılır.",
                        "Aktif konuşmacı ve bölünmüş ekran kadrajı sahneye göre otomatik uyum sağlar.",
                        "Her klip için kapak karesi ve dürüst SEO paketi tek dokunuşta hazır olur."
                    )
                    var idx = 0
                    while (t < src.durationMs) {
                        val end = (t + 3600L).coerceAtMost(src.durationMs)
                        add(SubtitleCue(startMs = t, endMs = end, text = phrases[idx % phrases.size]))
                        t = end
                        idx++
                    }
                }
            } else emptyList()

            val pass1Done = CompletableDeferred<List<ClipCandidate>>()
            ClipPipelineController.generateClips(
                context = this@MainActivity,
                overrideSubtitles = testSubtitles
            ) { pass1Done.complete(it) }
            val pass1Clips = pass1Done.await()

            var pass2Clips: List<ClipCandidate> = emptyList()
            if (runSecondPass) {
                ClipPipelineController.updateConfig { it.copy(excludePreviousClips = true) }
                val pass2Done = CompletableDeferred<List<ClipCandidate>>()
                ClipPipelineController.generateClips(
                    context = this@MainActivity,
                    overrideSubtitles = testSubtitles
                ) { pass2Done.complete(it) }
                pass2Clips = pass2Done.await()
            }

            activeTab = 1
            val finalState = ClipPipelineController.state.value
            writeE2eReport(
                outFile = File(File(filesDir, "e2e").apply { mkdirs() }, reportName),
                shortSourceWarning = finalState.shortSourceWarning,
                historyJobsCount = finalState.jobHistory.size,
                pass1 = pass1Clips,
                pass2 = pass2Clips
            )
        }
    }

    private fun writeE2eReport(
        outFile: File,
        shortSourceWarning: String?,
        historyJobsCount: Int,
        pass1: List<ClipCandidate>,
        pass2: List<ClipCandidate>
    ) {
        fun encodeList(list: List<ClipCandidate>) = JSONArray().apply {
            list.forEach { c ->
                put(JSONObject()
                    .put("jobId", c.jobId)
                    .put("index", c.index)
                    .put("status", c.status.name)
                    .put("startMs", c.startMs)
                    .put("endMs", c.endMs)
                    .put("durationMs", c.durationMs)
                    .put("resolvedCropMode", c.resolvedCropMode.name)
                    .put("outputPath", c.outputFile?.absolutePath ?: "")
                    .put("coverPath", c.coverImageFile?.absolutePath ?: "")
                    .put("hasSeo", c.seo != null)
                    .put("seoTitle", c.seo?.primaryTitle ?: "")
                    .put("healthPassed", c.exportInfo?.healthCheckPassed ?: false)
                    .put("fps", c.exportInfo?.fps?.toDouble() ?: 0.0)
                    .put("width", c.exportInfo?.width ?: 0)
                    .put("height", c.exportInfo?.height ?: 0))
            }
        }
        val root = JSONObject()
            .put("shortSourceWarning", shortSourceWarning ?: "")
            .put("historyJobsCount", historyJobsCount)
            .put("pass1", encodeList(pass1))
            .put("pass2", encodeList(pass2))
        runCatching { outFile.writeText(root.toString(2), Charsets.UTF_8) }
    }
}
