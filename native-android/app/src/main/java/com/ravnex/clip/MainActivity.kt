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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.OAuthPkceManager
import com.ravnex.clip.model.AudioProcessMode
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.model.QualityProfile
import com.ravnex.clip.model.ResolutionPreset
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleSizingMode
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.subtitle.SubtitleStyleStore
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
    private var pendingVaultUri by mutableStateOf<Uri?>(null)

    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ClipPipelineController.loadSourceVideo(this, uri)
        }
    }

    private val pickMultipleVideosLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            ClipPipelineController.enqueueSources(this, uris)
        }
    }

    private val pickBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { BackupRestoreManager.restoreFromUri(applicationContext, uri) }
                }
                res.onSuccess { summary ->
                    ClipPipelineController.reloadHistory(applicationContext)
                    ClipPipelineController.postToast(summary.noteTr)
                }.onFailure { e ->
                    ClipPipelineController.postToast("Yedek geri yüklenemedi: ${e.message}")
                }
            }
        }
    }

    private val pickKeyVaultLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pendingVaultUri = uri
        }
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Notification / media permissions are best-effort; OpenDocument SAF & MediaStore work without upfront prompts.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.ravnex.clip.i18n.AppLocaleManager.initIfNeeded(applicationContext)
        com.ravnex.clip.account.LocalAccountStore.getOrCreateProfile(applicationContext)
        ClipPipelineController.initIfNeeded(applicationContext)
        handleIncomingIntent(intent)

        setContent {
            val selectedAppLanguage by com.ravnex.clip.i18n.AppLocaleManager.selectedLanguage.collectAsState()
            com.ravnex.clip.i18n.ProvideRavnexLocale(language = selectedAppLanguage) {
                RavnexTheme {
                    val state by ClipPipelineController.state.collectAsState()
                    var vaultUnlockPass by remember { mutableStateOf("") }

                    LaunchedEffect(state.toastMessage) {
                        state.toastMessage?.let { msg ->
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                            ClipPipelineController.consumeToast()
                        }
                    }

                    pendingVaultUri?.let { uri ->
                        AlertDialog(
                            onDismissRequest = {
                                pendingVaultUri = null
                                vaultUnlockPass = ""
                            },
                            containerColor = RavnexColors.Surface,
                            title = { Text("Şifreli API Kasasını Aç", color = RavnexColors.TextPrimary, fontWeight = FontWeight.Bold) },
                            text = {
                                OutlinedTextField(
                                    value = vaultUnlockPass,
                                    onValueChange = { vaultUnlockPass = it },
                                    label = { Text("Kasa Parolası") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true
                                )
                            },
                            confirmButton = {
                                Button(
                                    enabled = vaultUnlockPass.isNotBlank(),
                                    onClick = {
                                        val pwd = vaultUnlockPass
                                        pendingVaultUri = null
                                        vaultUnlockPass = ""
                                        lifecycleScope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                runCatching { BackupRestoreManager.restoreEncryptedApiKeyVaultFromUri(applicationContext, uri, pwd) }
                                            }
                                            res.onSuccess { count ->
                                                oauthRefreshTick++
                                                ClipPipelineController.postToast("$count API anahtarı şifreli kasadan geri yüklendi ✓")
                                            }.onFailure { e ->
                                                ClipPipelineController.postToast("Kasa açılamadı: ${e.message}")
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Purple)
                                ) { Text("Kasayı Aç") }
                            },
                            dismissButton = {
                                OutlinedButton(onClick = {
                                    pendingVaultUri = null
                                    vaultUnlockPass = ""
                                }) { Text(com.ravnex.clip.i18n.appStr(R.string.action_cancel)) }
                            }
                        )
                    }

                    val reducedMotion = remember {
                        runCatching {
                            android.provider.Settings.Global.getFloat(
                                contentResolver,
                                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                                1f
                            ) == 0f
                        }.getOrDefault(false)
                    }
                    var showSplashOverlay by remember {
                        mutableStateOf(
                            !reducedMotion &&
                                com.ravnex.clip.storage.StudioPreferencesStore.isSplashIntroEnabled(applicationContext)
                        )
                    }
                    LaunchedEffect(showSplashOverlay) {
                        if (showSplashOverlay) {
                            delay(550L)
                            showSplashOverlay = false
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                    Scaffold(
                        containerColor = RavnexColors.Background,
                        bottomBar = {
                            NavigationBar(containerColor = RavnexColors.Surface) {
                                val totalClips = remember(state.clips, state.jobHistory) {
                                    val ids = HashSet<String>()
                                    state.clips.forEach { ids += it.id }
                                    state.jobHistory.forEach { job -> job.clips.forEach { ids += it.id } }
                                    ids.size
                                }
                                val tabs = listOf(
                                    Triple(com.ravnex.clip.i18n.appStr(R.string.nav_studio_v2), Icons.Rounded.PlayArrow, 0),
                                    Triple(com.ravnex.clip.i18n.appStr(R.string.nav_clips_v2, totalClips), Icons.AutoMirrored.Rounded.List, 1),
                                    Triple(com.ravnex.clip.i18n.appStr(R.string.nav_ai_center), Icons.Rounded.AccountCircle, 2),
                                    Triple(com.ravnex.clip.i18n.appStr(R.string.nav_publish), Icons.Rounded.Share, 3),
                                    Triple(com.ravnex.clip.i18n.appStr(R.string.nav_settings_v2), Icons.Rounded.Settings, 4)
                                )
                                tabs.forEach { (label, icon, idx) ->
                                    NavigationBarItem(
                                        selected = activeTab == idx,
                                        onClick = { activeTab = idx },
                                        icon = { Icon(icon, contentDescription = label) },
                                        label = {
                                            Text(
                                                text = label,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                            )
                                        },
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
                        var showPublishQueueDialog by remember { mutableStateOf(false) }
                        if (showPublishQueueDialog) {
                            com.ravnex.clip.ui.SocialPublishQueueDialog(onDismiss = { showPublishQueueDialog = false })
                        }
                        val v5SessionStore = remember { com.ravnex.clip.account.RavnexKeystoreSessionStore(applicationContext) }
                        var showRavnexAccountModal by remember { mutableStateOf(false) }
                        var showFirstLaunchAccountChoice by remember {
                            val isExistingUpgradingUser = state.jobHistory.isNotEmpty()
                            val alreadyHandled = v5SessionStore.isFirstLaunchAccountPromptDismissed() ||
                                v5SessionStore.getSession() != null ||
                                isExistingUpgradingUser
                            if (isExistingUpgradingUser && !v5SessionStore.isFirstLaunchAccountPromptDismissed()) {
                                v5SessionStore.setFirstLaunchAccountPromptDismissed(true)
                            }
                            mutableStateOf(!alreadyHandled)
                        }
                        if (showFirstLaunchAccountChoice) {
                            AlertDialog(
                                onDismissRequest = {
                                    v5SessionStore.setFirstLaunchAccountPromptDismissed(true)
                                    showFirstLaunchAccountChoice = false
                                },
                                containerColor = RavnexColors.Surface,
                                title = {
                                    Text(
                                        com.ravnex.clip.i18n.appStr(R.string.v5_account_title),
                                        color = RavnexColors.TextPrimary,
                                        fontWeight = FontWeight.Bold
                                    )
                                },
                                text = {
                                    Text(
                                        "RAVNEX Clip V5 tamamen çevrimdışı ve hesapsız çalışmaya devam eder. " +
                                            "İsterseniz kendi ücretsiz Supabase projenizle ortak RAVNEX hesabınızı bağlayıp ayar ve proje metadatanızı senkronize edebilirsiniz.",
                                        color = RavnexColors.TextSecondary,
                                        fontSize = 12.sp
                                    )
                                },
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            v5SessionStore.setFirstLaunchAccountPromptDismissed(true)
                                            showFirstLaunchAccountChoice = false
                                            showRavnexAccountModal = true
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                                    ) { Text(com.ravnex.clip.i18n.appStr(R.string.v5_welcome_account_btn)) }
                                },
                                dismissButton = {
                                    OutlinedButton(onClick = {
                                        v5SessionStore.setFirstLaunchAccountPromptDismissed(true)
                                        showFirstLaunchAccountChoice = false
                                    }) { Text(com.ravnex.clip.i18n.appStr(R.string.v5_welcome_guest_btn)) }
                                }
                            )
                        }
                        if (showRavnexAccountModal) {
                            com.ravnex.clip.ui.RavnexAccountSyncDialog(
                                onDismiss = { showRavnexAccountModal = false },
                                oauthRefreshTick = oauthRefreshTick
                            )
                        }
                        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                            androidx.compose.animation.Crossfade(
                                targetState = activeTab,
                                animationSpec = androidx.compose.animation.core.tween(
                                    durationMillis = if (reducedMotion) 0 else 140
                                ),
                                label = "main_tab_crossfade"
                            ) { tab ->
                            when (tab) {
                                0 -> StudioScreen(
                                    state = state,
                                    onPickVideo = {
                                        requestNotificationPermissionIfNeeded()
                                        pickVideoLauncher.launch(arrayOf("video/*"))
                                    },
                                    onPickMultipleVideos = {
                                        requestNotificationPermissionIfNeeded()
                                        pickMultipleVideosLauncher.launch(arrayOf("video/*"))
                                    },
                                    onOpenAccounts = { activeTab = 2 },
                                    onNavigateToClips = { activeTab = 1 }
                                )
                                1 -> ClipsScreen(
                                    state = state,
                                    onGoToStudio = { activeTab = 0 },
                                    onAddToPublishQueue = { selectedClips ->
                                        selectedClips.forEach { c ->
                                            val draft = com.ravnex.clip.social.PublicationQueueEngine.createDraftFromClip(c)
                                            com.ravnex.clip.social.PublicationQueueStore.upsert(applicationContext, draft)
                                        }
                                        ClipPipelineController.postToast("${selectedClips.size} klip Yayın Kuyruğu'na eklendi (onay bekliyor) ✓")
                                        activeTab = 3
                                    }
                                )
                                2 -> AccountsScreen(
                                    state = state,
                                    oauthRefreshTick = oauthRefreshTick,
                                    onNavigateToClips = { activeTab = 1 }
                                )
                                3 -> com.ravnex.clip.ui.PublishHubScreen(
                                    state = state,
                                    oauthRefreshTick = oauthRefreshTick,
                                    onNavigateToClips = { activeTab = 1 }
                                )
                                4 -> SettingsScreen(
                                    onImportBackupJson = {
                                        pickBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                    },
                                    onImportEncryptedKeyVault = {
                                        pickKeyVaultLauncher.launch(arrayOf("*/*"))
                                    },
                                    onOpenAccounts = { activeTab = 2 }
                                )
                            }
                            }
                        }
                    }
                    // Opt-in Cold-Start Brand Logo Reveal (default OFF, respects system reduced-motion!)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showSplashOverlay,
                        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(220))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(RavnexColors.Background),
                            contentAlignment = androidx.compose.ui.Alignment.Center
                        ) {
                            androidx.compose.foundation.layout.Column(
                                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                            ) {
                                Text("RAVNEX CLIP", color = RavnexColors.TextPrimary, fontSize = 28.sp, fontWeight = FontWeight.Black)
                                Text("Connected AI Ecosystem · v${BuildConfig.VERSION_NAME}", color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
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

        // 1. OAuth 2.0 PKCE callbacks: /openrouter, /youtube, /ravnex (strict path + CSRF state verification!)
        val data: Uri? = intent.data
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == "ravnexclip" && data.host == "oauth") {
            when (data.path) {
                "/openrouter" -> if (!data.getQueryParameter("code").isNullOrBlank()) {
                    activeTab = 2
                    lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { OAuthPkceManager(ApiKeyStore(applicationContext)).exchangeOpenRouterCallback(data) }
                        }
                        result.onSuccess {
                            oauthRefreshTick++
                            ClipPipelineController.postToast("OpenRouter hesabınız OAuth PKCE ile bağlandı ✓")
                        }.onFailure { e ->
                            ClipPipelineController.postToast("OpenRouter girişi başarısız: ${e.message}")
                        }
                    }
                } else {
                    ClipPipelineController.postToast("Geçersiz veya eksik OpenRouter OAuth yanıtı reddedildi.")
                }
                "/youtube" -> {
                    activeTab = 3
                    lifecycleScope.launch {
                        val outcome = withContext(Dispatchers.IO) {
                            com.ravnex.clip.social.SocialOAuthManager.handleCallbackUri(data, ApiKeyStore(applicationContext))
                        }
                        oauthRefreshTick++
                        ClipPipelineController.postToast(outcome.messageTr)
                    }
                }
                "/ravnex" -> {
                    activeTab = 2
                    val code = data.getQueryParameter("code")?.trim().orEmpty()
                    val returnedState = data.getQueryParameter("state")?.trim().orEmpty()
                    lifecycleScope.launch {
                        val store = com.ravnex.clip.account.RavnexKeystoreSessionStore(applicationContext)
                        val pending = store.consumeOAuthPkce()
                        if (code.isBlank() || pending == null || pending.second != returnedState) {
                            ClipPipelineController.postToast("RAVNEX OAuth güvenlik doğrulaması (PKCE/state) başarısız.")
                            return@launch
                        }
                        val repo = com.ravnex.clip.account.SupabaseAuthRepository(
                            appId = com.ravnex.clip.account.RavnexAppId.CLIP,
                            sessionStore = store,
                            isAllCloudOff = { ApiKeyStore(applicationContext).isAllCloudOff() }
                        )
                        val res = repo.exchangeOAuthPkceCode(code, pending.first)
                        oauthRefreshTick++
                        when (res) {
                            is com.ravnex.clip.account.AccountOpResult.Success ->
                                ClipPipelineController.postToast("RAVNEX hesabı Google PKCE ile bağlandı ✓")
                            else ->
                                ClipPipelineController.postToast("RAVNEX OAuth girişi tamamlanamadı.")
                        }
                    }
                }
                else -> ClipPipelineController.postToast("Geçersiz veya bilinmeyen OAuth geri dönüş yolu reddedildi.")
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

        // 3. Automated debug-only V4 E2E & Upgrade verification hooks
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable && intent.getBooleanExtra("ravnex_upgrade_probe", false)) {
            runUpgradePersistenceProbe(intent)
            return
        }
        if (isDebuggable && (intent.getBooleanExtra("ravnex_local_smoke", false) || intent.getBooleanExtra("ravnex_e2e_test", false))) {
            runAutomatedEmulatorE2e(intent)
        }
    }

    /**
     * Debug-only 2-version in-place upgrade persistence probe (v40 -> v41):
     *  - phase="seed" writes sentinel multi-format job history + V4 custom subtitle preset on v40.
     *  - phase="verify" checks after `adb install -r v41` that ALL fields survived with zero data loss!
     */
    private fun runUpgradePersistenceProbe(intent: Intent) {
        val phase = intent.getStringExtra("probe_phase") ?: "verify"
        val outFile = File(File(filesDir, "e2e").apply { mkdirs() }, "upgrade_probe_${phase}.json")
        lifecycleScope.launch(Dispatchers.IO) {
            val sentinelJobId = "upgrade_sentinel_job_v45"
            val sentinelPresetName = "UpgradeSentinelStyleV45"
            val styleStore = SubtitleStyleStore(applicationContext)
            if (phase == "seed") {
                val v4Style = SubtitleStyle()
                    .withPreset(SubtitlePreset.WORD_PILL_ACCENT)
                    .copy(sizingMode = SubtitleSizingMode.FIXED, speakerColorCoding = true)
                JobHistoryStore.saveJobRecord(
                    applicationContext,
                    JobRecord(
                        jobId = sentinelJobId,
                        createdAtMs = 1795770000000L,
                        sourceFingerprint = "fp_upgrade_sentinel_v45",
                        sourceDisplayName = "upgrade_sentinel_v45.mp4",
                        sourceDurationMs = 45_000L,
                        sourceResolution = "1920x1080",
                        sourceFps = 30f,
                        platform = TargetPlatform.YOUTUBE_LANDSCAPE,
                        clips = listOf(
                            ClipCandidate(
                                id = "clip_upgrade_sentinel_v45_1",
                                jobId = sentinelJobId,
                                sourceFingerprint = "fp_upgrade_sentinel_v45",
                                sourceDisplayName = "upgrade_sentinel_v45.mp4",
                                index = 1,
                                title = "Upgrade Persistence Sentinel V4.5",
                                startMs = 0L,
                                endMs = 15_000L,
                                score = 90f,
                                reason = "Upgrade persistence test v45->v46",
                                selectionSource = "Test Sentinel",
                                aspectRatio = VideoAspectRatio.LANDSCAPE_16_9,
                                outputWidth = 1920,
                                outputHeight = 1080,
                                subtitleStyle = v4Style,
                                status = ClipStatus.READY
                            )
                        ),
                        completed = true
                    )
                )
                styleStore.saveCustomPreset(sentinelPresetName, v4Style)
                com.ravnex.clip.storage.StudioPreferencesStore.save(
                    applicationContext,
                    com.ravnex.clip.model.ExportConfig(
                        clipCount = 5,
                        translateTo = com.ravnex.clip.model.LanguageOption.ENGLISH_GB,
                        aiQualityProfile = com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY
                    )
                )
                com.ravnex.clip.account.LocalAccountStore.updateDisplayName(applicationContext, "UpgradeGuestV45")
                com.ravnex.clip.i18n.AppLocaleManager.setLanguage(
                    applicationContext,
                    com.ravnex.clip.i18n.AppLanguage.ENGLISH_GB,
                    allowSystemLocaleSync = false
                )
                ClipPipelineController.reloadHistory(applicationContext)
            }
            val history = JobHistoryStore.loadHistory(applicationContext)
            val customStyles = styleStore.listCustomPresets()
            val savedPrefs = com.ravnex.clip.storage.StudioPreferencesStore.load(applicationContext)
            val savedProfile = com.ravnex.clip.account.LocalAccountStore.getOrCreateProfile(applicationContext)
            val savedLangTag = com.ravnex.clip.i18n.AppLocaleManager.getPersistedTag(applicationContext)
            val foundJob = history.firstOrNull { it.jobId == sentinelJobId }
            val foundStyle = customStyles.firstOrNull { it.name == sentinelPresetName }
            val preservedAspect = foundJob?.clips?.firstOrNull()?.aspectRatio == VideoAspectRatio.LANDSCAPE_16_9
            val preservedSizing = foundStyle?.style?.sizingMode == SubtitleSizingMode.FIXED &&
                foundStyle.style.highlightBoxActiveWord
            val preservedV45Prefs = savedPrefs.clipCount == 5 &&
                savedPrefs.translateTo == com.ravnex.clip.model.LanguageOption.ENGLISH_GB &&
                savedPrefs.aiQualityProfile == com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY
            val preservedGuestAndLang = savedProfile.displayName == "UpgradeGuestV45" &&
                savedProfile.guestId.startsWith("guest_") &&
                savedLangTag == "en-GB"
            val report = JSONObject()
                .put("phase", phase)
                .put("versionCode", BuildConfig.VERSION_CODE)
                .put("versionName", BuildConfig.VERSION_NAME)
                .put("foundSentinelJob", foundJob != null)
                .put("foundSentinelStyle", foundStyle != null)
                .put("preservedAspectRatio", preservedAspect)
                .put("preservedV4SubtitleStyle", preservedSizing)
                .put("preservedV45StudioPrefs", preservedV45Prefs)
                .put("preservedGuestAndLocale", preservedGuestAndLang)
                .put("guestId", savedProfile.guestId)
                .put("savedLangTag", savedLangTag)
                .put("historyCount", history.size)
                .put("customStyleCount", customStyles.size)
            runCatching { outFile.writeText(report.toString(2), Charsets.UTF_8) }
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
        val targetRes = ResolutionPreset.fromIdOrName(intent.getStringExtra("resolution") ?: "1080p")
        val rawRatios = intent.getStringExtra("aspect_ratios") ?: "9:16"
        val ratios = rawRatios.split(",").mapNotNull { token ->
            val trimmed = token.trim()
            if (trimmed.isEmpty()) null else VideoAspectRatio.fromIdOrName(trimmed)
        }.ifEmpty { listOf(VideoAspectRatio.VERTICAL_9_16) }
        val clipCount = intent.getIntExtra("clip_count", 3).coerceIn(1, 6)
        val minSec = intent.getIntExtra("min_sec", 10).coerceIn(3, 60)
        val maxSec = intent.getIntExtra("max_sec", 24).coerceIn(minSec, 120)
        val withTurkishSubtitles = intent.getBooleanExtra("with_subtitles", true)
        val cropModeName = intent.getStringExtra("crop_mode") ?: CropMode.SMART_AUTO.name
        val cropMode = runCatching { CropMode.valueOf(cropModeName) }.getOrDefault(CropMode.SMART_AUTO)
        val contentTypeName = intent.getStringExtra("content_type") ?: VideoContentType.AUTO.name
        val contentType = runCatching { VideoContentType.valueOf(contentTypeName) }.getOrDefault(VideoContentType.AUTO)
        val audioModeName = intent.getStringExtra("audio_mode") ?: AudioProcessMode.SPEECH_NORMALIZE_LIMITER.name
        val audioMode = runCatching { AudioProcessMode.valueOf(audioModeName) }.getOrDefault(AudioProcessMode.SPEECH_NORMALIZE_LIMITER)
        val excludePrev = intent.getBooleanExtra("exclude_previous", true)
        val allowShort = intent.getBooleanExtra("allow_short", false)
        val runSecondPass = intent.getBooleanExtra("run_second_pass", false)
        val reportName = intent.getStringExtra("report_name") ?: "e2e_result.json"

        ClipPipelineController.updateConfig {
            it.copy(
                outputAspectRatios = ratios,
                resolution = targetRes,
                fps = targetFps,
                qualityProfile = QualityProfile.HIGH,
                audioProcessMode = audioMode,
                contentType = contentType,
                clipCount = clipCount,
                minDurationSec = minSec,
                maxDurationSec = maxSec,
                excludePreviousClips = excludePrev,
                cropMode = cropMode,
                generateSeoAndCover = true,
                subtitleStyle = it.subtitleStyle
                    .withPreset(SubtitlePreset.HORMOZI_YELLOW)
                    .copy(
                        enabled = withTurkishSubtitles,
                        sizingMode = SubtitleSizingMode.FIXED,
                        position = SubtitlePosition.BOTTOM,
                        maxLines = 2
                    )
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
                        "Kısa cümle!",
                        "RAVNEX Clip V4 sabit yazı boyutuyla uzun Türkçe cümleleri küçültmeden doğal parçalara ayırır.",
                        "Çoklu format desteğiyle 9:16, 16:9, 1:1 ve 21:9 videolar tek analizle üretilir.",
                        "Akıllı kadraj konuşmacıyı kesmeden ortalar ve güvenli baş boşluğu bırakır."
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
                overrideSubtitles = testSubtitles,
                allowContinueWithoutAsr = true,
                allowOutOfRangeShortSource = allowShort
            ) { pass1Done.complete(it) }
            val pass1Clips = pass1Done.await()

            var pass2Clips: List<ClipCandidate> = emptyList()
            if (runSecondPass) {
                ClipPipelineController.updateConfig { it.copy(excludePreviousClips = true) }
                val pass2Done = CompletableDeferred<List<ClipCandidate>>()
                ClipPipelineController.generateClips(
                    context = this@MainActivity,
                    overrideSubtitles = testSubtitles,
                    allowContinueWithoutAsr = true,
                    allowOutOfRangeShortSource = allowShort
                ) { pass2Done.complete(it) }
                pass2Clips = pass2Done.await()
            }

            activeTab = 1
            val finalState = ClipPipelineController.state.value
            writeE2eReport(
                outFile = File(File(filesDir, "e2e").apply { mkdirs() }, reportName),
                shortSourceWarning = finalState.shortSourceWarning,
                burnedSubtitleRiskWarning = finalState.burnedSubtitleRiskWarning,
                historyJobsCount = finalState.jobHistory.size,
                pass1 = pass1Clips,
                pass2 = pass2Clips
            )
        }
    }

    private fun writeE2eReport(
        outFile: File,
        shortSourceWarning: String?,
        burnedSubtitleRiskWarning: String?,
        historyJobsCount: Int,
        pass1: List<ClipCandidate>,
        pass2: List<ClipCandidate>
    ) {
        fun encodeList(list: List<ClipCandidate>) = JSONArray().apply {
            list.forEach { c ->
                val srtLen = if (c.subtitles.isNotEmpty()) SubtitleParser.toSrt(c.subtitles).length else 0
                val vttLen = if (c.subtitles.isNotEmpty()) SubtitleParser.toVtt(c.subtitles).length else 0
                val obj = JSONObject()
                    .put("jobId", c.jobId)
                    .put("index", c.index)
                    .put("status", c.status.name)
                    .put("aspectRatio", c.aspectRatio.id)
                    .put("outputWidth", c.outputWidth)
                    .put("outputHeight", c.outputHeight)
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
                    .put("height", c.exportInfo?.height ?: 0)
                    .put("bitrateKbps", c.exportInfo?.bitrateKbps ?: 0)
                    .put("targetBitrateKbps", c.exportInfo?.targetBitrateKbps ?: 0)
                    .put("avSyncDriftMs", c.exportInfo?.avSyncDriftMs ?: 0L)
                    .put("renderDurationMs", c.exportInfo?.renderDurationMs ?: 0L)
                    .put("subtitleSizingMode", c.subtitleStyle.sizingMode.name)
                    .put("srtLength", srtLen)
                    .put("vttLength", vttLen)
                    .put("hasRealWordTimestamps", c.subtitles.any { it.hasRealWordTimestamps })
                c.cropMetrics?.let { cm ->
                    obj.put(
                        "cropMetrics",
                        JSONObject()
                            .put("faceInFrameRatio", cm.faceInFrameRatio.toDouble())
                            .put("totalFaceFrames", cm.totalFaceFrames)
                            .put("speakerSwitchCount", cm.speakerSwitchCount)
                            .put("excessiveJumpCount", cm.excessiveJumpCount)
                            .put("lowConfidenceFallbackFrames", cm.lowConfidenceFallbackFrames)
                            .put("analysisTimeMs", cm.analysisTimeMs)
                            .put("sceneCount", cm.sceneCount)
                            .put("modeSwitchCount", cm.modeSwitchCount)
                            .put("blurFrameRatio", cm.blurFrameRatio.toDouble())
                            .put("splitFrameRatio", cm.splitFrameRatio.toDouble())
                            .put("splitSeamViolationCount", cm.splitSeamViolationCount)
                            .put("splitDuplicateViolationCount", cm.splitDuplicateViolationCount)
                            .put("fallbackWarningTr", cm.fallbackWarningTr ?: "")
                            .put("detectedShotCount", cm.detectedShotCount)
                            .put("hardCutCount", cm.hardCutCount)
                            .put("dissolveCount", cm.dissolveCount)
                            .put("identitySwitchCount", cm.identitySwitchCount)
                            .put("jitterRmsNorm", cm.jitterRmsNorm.toDouble())
                            .put("avgSharpAreaRatio", cm.avgSharpAreaRatio.toDouble())
                            .put("crossShotLeakCount", cm.crossShotLeakCount)
                            .put("directorSummaryTr", cm.directorSummaryTr)
                    )
                }
                put(obj)
            }
        }
        val root = JSONObject()
            .put("versionCode", BuildConfig.VERSION_CODE)
            .put("versionName", BuildConfig.VERSION_NAME)
            .put("isPermanentReleaseSigned", BuildConfig.IS_PERMANENT_RELEASE_SIGNED)
            .put("shortSourceWarning", shortSourceWarning ?: "")
            .put("burnedSubtitleRiskWarning", burnedSubtitleRiskWarning ?: "")
            .put("historyJobsCount", historyJobsCount)
            .put("pass1", encodeList(pass1))
            .put("pass2", encodeList(pass2))
        runCatching { outFile.writeText(root.toString(2), Charsets.UTF_8) }
    }
}
