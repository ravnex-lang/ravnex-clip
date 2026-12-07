package com.ravnex.clip.ui

import android.content.Context
import android.os.Build
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import com.ravnex.clip.BuildConfig
import com.ravnex.clip.R
import com.ravnex.clip.account.AccountOpResult
import com.ravnex.clip.account.AndroidPrefsKeyValueStorage
import com.ravnex.clip.account.CloudBackendStatus
import com.ravnex.clip.account.LocalAccountStore
import com.ravnex.clip.account.RavnexAppId
import com.ravnex.clip.account.RavnexCloudEndpointConfig
import com.ravnex.clip.account.RavnexDeviceRecord
import com.ravnex.clip.account.RavnexKeystoreSessionStore
import com.ravnex.clip.account.SupabaseAuthRepository
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.brand.BrandProfileStore
import com.ravnex.clip.i18n.appStr
import com.ravnex.clip.pipeline.ClipPipelineController
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.storage.ProductionPresetStore
import com.ravnex.clip.storage.StudioPreferencesStore
import com.ravnex.clip.subtitle.SubtitleStyleStore
import com.ravnex.clip.sync.ConflictResolutionStrategy
import com.ravnex.clip.sync.GuestMigrationChoice
import com.ravnex.clip.sync.GuestMigrationSummary
import com.ravnex.clip.sync.RavnexSyncEngine
import com.ravnex.clip.sync.RavnexSyncJobService
import com.ravnex.clip.sync.SupabaseSyncTransport
import com.ravnex.clip.sync.SyncEntityType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

/**
 * V5 Connected RAVNEX Ecosystem Account, Multi-App Profile, Device Registry &
 * Offline-First Cloud Sync Modal/Screen.
 *
 * Strictly truthful:
 * - Shows `NOT_PROVISIONED` whenever no valid Supabase HTTPS endpoint + publishable key is configured.
 * - Never embeds `service_role` keys; rejects them immediately.
 * - Never uploads API keys, OAuth tokens, or video files; never forces login over local guest mode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RavnexAccountSyncDialog(
    onDismiss: () -> Unit,
    oauthRefreshTick: Int = 0
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        androidx.compose.material3.Surface(
            color = RavnexColors.Background,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 20.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
        ) {
            RavnexAccountSyncContent(
                oauthRefreshTick = oauthRefreshTick,
                onClose = onDismiss
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RavnexAccountSyncContent(
    oauthRefreshTick: Int = 0,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apiKeyStore = remember(context) { ApiKeyStore(context) }
    val sessionStore = remember(context) { RavnexKeystoreSessionStore(context) }
    val syncStorage = remember(context) {
        AndroidPrefsKeyValueStorage(
            context.applicationContext.getSharedPreferences(RavnexSyncJobService.SYNC_PREFS_FILE, Context.MODE_PRIVATE)
        )
    }
    val syncTransport = remember(sessionStore) { SupabaseSyncTransport(RavnexAppId.CLIP, sessionStore) }
    val syncEngine = remember(syncStorage, syncTransport) { RavnexSyncEngine(RavnexAppId.CLIP, syncStorage, syncTransport) }
    val authRepo = remember(sessionStore, syncEngine) {
        SupabaseAuthRepository(
            appId = RavnexAppId.CLIP,
            sessionStore = sessionStore,
            isAllCloudOff = { syncEngine.isAllCloudOff() || apiKeyStore.isAllCloudOff() }
        )
    }

    var uiTick by remember { mutableIntStateOf(0) }
    val endpointCfg = remember(uiTick, oauthRefreshTick) { sessionStore.getEndpointConfig() }
    val session = remember(uiTick, oauthRefreshTick) { sessionStore.getSession() }
    var syncPrefs by remember(uiTick) { mutableStateOf(syncEngine.loadPreferences()) }
    var quotaPaused by remember { mutableStateOf(false) }
    val backendStatus = remember(uiTick, oauthRefreshTick, syncPrefs, quotaPaused) {
        sessionStore.computeBackendStatus(
            allCloudOff = syncPrefs.allCloudOff || apiKeyStore.isAllCloudOff(),
            quotaOrPaused = quotaPaused
        )
    }

    var projectUrlDraft by remember { mutableStateOf(endpointCfg?.projectUrl.orEmpty()) }
    var publishableKeyDraft by remember { mutableStateOf(endpointCfg?.publishableKey.orEmpty()) }
    var emailDraft by remember { mutableStateOf(session?.email.orEmpty()) }
    var passwordDraft by remember { mutableStateOf("") }
    var displayNameDraft by remember(session?.userId) {
        mutableStateOf(
            session?.let { sessionStore.getCachedProfile(it.userId)?.displayName }
                ?: LocalAccountStore.getOrCreateProfile(context).displayName
        )
    }
    var otpCodeDraft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var devices by remember { mutableStateOf<List<RavnexDeviceRecord>>(emptyList()) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var deletePhrase by remember { mutableStateOf("") }

    val activeUid = session?.userId
    val outboxCount = remember(uiTick, activeUid) { activeUid?.let { syncEngine.loadOutbox(it).size } ?: 0 }
    val conflicts = remember(uiTick, activeUid) { activeUid?.let { syncEngine.loadConflicts(it) }.orEmpty() }
    val lastAckMs = remember(uiTick, activeUid) { activeUid?.let { syncEngine.getLastAckAtMs(it) } ?: 0L }
    val showGuestMigration = remember(uiTick, activeUid) {
        activeUid != null && !sessionStore.isGuestMigrationHandledFor(activeUid)
    }
    val guestSummary = remember(showGuestMigration) {
        if (!showGuestMigration) null else buildGuestMigrationSummary(context)
    }

    if (showDeleteDialog && session != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false; deletePhrase = "" },
            containerColor = RavnexColors.Surface,
            title = { Text("RAVNEX Hesabını Sil (Tüm Ekosistem)", color = RavnexColors.Error, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "DİKKAT: Bu ortak RAVNEX hesabı Clip, Edit, Karar, Tools ve Web uygulamalarının tamamını etkiler. " +
                            "Devam etmek için aşağıya 'HESABI SIL' yazın.",
                        color = RavnexColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = deletePhrase,
                        onValueChange = { deletePhrase = it },
                        label = { Text("Onay için: HESABI SIL") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && deletePhrase.trim().equals("HESABI SIL", ignoreCase = true),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Error),
                    onClick = {
                        val phrase = deletePhrase
                        showDeleteDialog = false
                        deletePhrase = ""
                        scope.launch {
                            busy = true
                            val res = authRepo.requestCrossAppAccountDeletion(session, phrase)
                            busy = false
                            when (res) {
                                is AccountOpResult.Success -> {
                                    syncEngine.clearAccountSyncState(session.userId)
                                    RavnexSyncJobService.cancel(context)
                                    statusBanner = res.data.messageTr
                                    uiTick++
                                }
                                else -> statusBanner = extractOpError(res)
                            }
                        }
                    }
                ) { Text("Silme Talebini Onayla") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDeleteDialog = false; deletePhrase = "" }) {
                    Text(appStr(R.string.action_cancel))
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    appStr(R.string.v5_account_title),
                    color = RavnexColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "V5 · ravnex-account-v1 · app_id=${RavnexAppId.CLIP.id}",
                    color = RavnexColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            OutlinedButton(onClick = onClose) { Text("Kapat", fontSize = 12.sp) }
        }

        val statusColor = when (backendStatus) {
            CloudBackendStatus.SIGNED_IN -> RavnexColors.Success
            CloudBackendStatus.ALL_CLOUD_OFF, CloudBackendStatus.PAUSED_OR_QUOTA -> RavnexColors.Warning
            CloudBackendStatus.SESSION_EXPIRED -> RavnexColors.Error
            else -> RavnexColors.Purple
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusPill(backendStatus.labelTr, statusColor)
            StatusPill("Video/API Anahtarı Buluta GİTMEZ", RavnexColors.Success)
        }

        statusBanner?.let { msg ->
            Text(msg, color = RavnexColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }

        // 1. MASTER ALL-CLOUD-OFF KILL SWITCH
        SectionCard(
            title = appStr(R.string.v5_all_cloud_off_title),
            subtitle = "Açıldığında hem RAVNEX hesap senkronizasyonu hem de tüm bulut AI istekleri anında durdurulur. " +
                "Kapalıyken AI 'Sadece Yerel' politikası ile Hesap Senkronizasyonu birbirinden bağımsız yönetilir."
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Tüm Bulut İşlemlerini Kapat", color = RavnexColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Switch(
                    checked = syncPrefs.allCloudOff || apiKeyStore.isAllCloudOff(),
                    onCheckedChange = { checked ->
                        syncPrefs = syncEngine.setAllCloudOff(checked)
                        apiKeyStore.setAllCloudOff(checked)
                        if (checked) RavnexSyncJobService.cancel(context)
                        statusBanner = if (checked) {
                            "Tüm bulut işlemleri kapatıldı (sıfır ağ trafiği; yerel üretim sürer) ✓"
                        } else {
                            "Ana bulut kilidi kaldırıldı."
                        }
                        uiTick++
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Warning)
                )
            }
        }

        // 2. SERVER PROVISIONING / ENDPOINT CONFIGURATION (SAFE PUBLISHABLE KEY ONLY!)
        SectionCard(
            title = appStr(R.string.v5_server_config_title),
            subtitle = "Kart gerektirmeyen ücretsiz Supabase projenizin HTTPS URL ve Publishable/Anon anahtarını girin. " +
                "service_role veya DB şifresi ASLA girilmez (güvenlik gereği engellenir). Free limit: 500 MB DB, 1 GB özel depolama, 2 e-posta/saat, 7 gün hareketsizlikte duraklama."
        ) {
            OutlinedTextField(
                value = projectUrlDraft,
                onValueChange = { projectUrlDraft = it },
                label = { Text("Supabase HTTPS Project URL") },
                placeholder = { Text("https://xxxxx.supabase.co") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = publishableKeyDraft,
                onValueChange = { publishableKeyDraft = it },
                label = { Text("Publishable / Anon Key (Yalnızca Genel Anahtar)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !busy,
                    onClick = {
                        val cfg = RavnexCloudEndpointConfig(projectUrlDraft.trim(), publishableKeyDraft.trim())
                        val res = sessionStore.saveEndpointConfig(cfg, allowLoopbackHttp = false)
                        statusBanner = if (res.valid) {
                            "Sunucu yapılandırması doğrulandı ve şifreli kasaya kaydedildi ✓"
                        } else {
                            res.errorTr ?: "Geçersiz yapılandırma."
                        }
                        uiTick++
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Kaydet", fontSize = 12.sp) }

                OutlinedButton(
                    enabled = !busy && endpointCfg != null,
                    onClick = {
                        sessionStore.clearEndpointConfig()
                        RavnexSyncJobService.cancel(context)
                        projectUrlDraft = ""
                        publishableKeyDraft = ""
                        statusBanner = "Sunucu bağlantısı kaldırıldı; yerel misafir modu aktif."
                        uiTick++
                    }
                ) { Text("Temizle", fontSize = 12.sp) }
            }
        }

        // 3. AUTHENTICATION OR SIGNED-IN PROFILE
        if (session == null) {
            SectionCard(
                title = appStr(R.string.v5_auth_card_title),
                subtitle = "Hesap tamamen isteğe bağlıdır. İstediğiniz zaman misafir olarak ücretsiz yerel üretim yapmaya devam edebilirsiniz."
            ) {
                OutlinedTextField(
                    value = emailDraft,
                    onValueChange = { emailDraft = it },
                    label = { Text("E-posta") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = passwordDraft,
                    onValueChange = { passwordDraft = it },
                    label = { Text("Şifre (kayıt için en az 8 karakter)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = displayNameDraft,
                    onValueChange = { displayNameDraft = it },
                    label = { Text("Görünen Ad (Kayıt / Profil)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !busy && endpointCfg != null,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = authRepo.signInEmail(emailDraft, passwordDraft)
                                if (res is AccountOpResult.Success) {
                                    passwordDraft = ""
                                    authRepo.registerDevice(
                                        res.data,
                                        RavnexDeviceRecord(
                                            deviceId = sessionStore.getOrCreateDeviceId(),
                                            appId = RavnexAppId.CLIP.id,
                                            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                                            appVersion = BuildConfig.VERSION_NAME
                                        )
                                    )
                                    statusBanner = "RAVNEX hesabına giriş yapıldı ✓"
                                } else {
                                    statusBanner = extractOpError(res)
                                }
                                busy = false
                                uiTick++
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) { Text("Giriş Yap", fontSize = 12.sp) }

                    OutlinedButton(
                        enabled = !busy && endpointCfg != null,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = authRepo.signUpEmail(emailDraft, passwordDraft, displayNameDraft)
                                statusBanner = when (res) {
                                    is AccountOpResult.Success -> res.noticeTr ?: "Kayıt tamamlandı ✓"
                                    else -> extractOpError(res)
                                }
                                busy = false
                                uiTick++
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Kayıt Ol", fontSize = 12.sp) }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = !busy && endpointCfg != null,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = authRepo.sendPasswordReset(emailDraft)
                                statusBanner = when (res) {
                                    is AccountOpResult.Success -> res.noticeTr ?: "Şifre sıfırlama gönderildi."
                                    else -> extractOpError(res)
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Şifre Sıfırla", fontSize = 11.sp) }

                    OutlinedButton(
                        enabled = !busy && endpointCfg != null,
                        onClick = {
                            val (verifier, challenge, state) = generatePkceBundle()
                            sessionStore.saveOAuthPkce(verifier, state)
                            when (val urlRes = authRepo.buildGoogleOAuthPkceUrl(challenge, state)) {
                                is AccountOpResult.Success -> {
                                    runCatching {
                                        CustomTabsIntent.Builder().build().launchUrl(context, urlRes.data.toUri())
                                    }.onFailure {
                                        statusBanner = "Tarayıcı açılamadı: ${it.message}"
                                    }
                                }
                                else -> statusBanner = extractOpError(urlRes)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Google (PKCE)", fontSize = 11.sp) }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = otpCodeDraft,
                        onValueChange = { otpCodeDraft = it },
                        label = { Text("E-posta OTP Kodu") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        enabled = !busy && endpointCfg != null,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = if (otpCodeDraft.isBlank()) {
                                    authRepo.sendEmailOtp(emailDraft)
                                } else {
                                    authRepo.verifyEmailOtp(emailDraft, otpCodeDraft)
                                }
                                statusBanner = when (res) {
                                    is AccountOpResult.Success -> {
                                        otpCodeDraft = ""
                                        res.noticeTr ?: "OTP işlemi başarılı ✓"
                                    }
                                    else -> extractOpError(res)
                                }
                                busy = false
                                uiTick++
                            }
                        }
                    ) { Text(if (otpCodeDraft.isBlank()) "Kod Gönder" else "Doğrula", fontSize = 11.sp) }
                }
            }
        } else {
            // FIRST-LINK GUEST MIGRATION PREVIEW (NEVER silent upload or delete!)
            if (guestSummary != null && guestSummary.totalItemCount > 0) {
                SectionCard(
                    title = appStr(R.string.v5_guest_migration_title),
                    subtitle = "Bu cihazda misafir modunda oluşturulmuş ${guestSummary.totalItemCount} kayıt bulundu: " +
                        "${guestSummary.jobsCount} iş geçmişi, ${guestSummary.customSubtitlePresetsCount} altyazı stili, " +
                        "${guestSummary.customProductionPresetsCount} üretim preseti, ${guestSummary.brandProfilesCount} marka profili. " +
                        "Hiçbir veri izniniz olmadan buluta yüklenmez veya silinmez."
                ) {
                    GuestMigrationChoice.entries.forEach { choice ->
                        OutlinedButton(
                            onClick = {
                                scope.launch(Dispatchers.IO) {
                                    if (choice == GuestMigrationChoice.MERGE_SELECTED_TO_ACCOUNT) {
                                        enqueueSafeGuestMetadataSnapshot(context, syncEngine, session.userId)
                                    }
                                    sessionStore.markGuestMigrationHandledFor(session.userId)
                                    withContext(Dispatchers.Main) {
                                        statusBanner = when (choice) {
                                            GuestMigrationChoice.MERGE_SELECTED_TO_ACCOUNT ->
                                                "Seçili misafir metadatası güvenli kuyruğa eklendi (API anahtarları ve videolar hariç) ✓"
                                            GuestMigrationChoice.KEEP_LOCAL_ONLY_NO_UPLOAD ->
                                                "Misafir verileri yalnızca bu cihazda bırakıldı ✓"
                                            GuestMigrationChoice.START_FRESH_KEEP_LOCAL_BACKUP ->
                                                "Temiz hesap görünümü açıldı; yerel misafir verileri silinmedi ✓"
                                        }
                                        uiTick++
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        ) { Text(choice.labelTr, fontSize = 11.sp, color = RavnexColors.TextPrimary) }
                    }
                }
            }

            // PROFILE & CONNECTED DEVICES CARD
            SectionCard(
                title = "RAVNEX Profili & Ekosistem Cihazları",
                subtitle = "E-posta: ${session.email} · UID: ${session.userId.take(10)}… · Ortak Ekosistem: Clip (aktif), Edit/Karar/Tools/Web (sözleşme hazır)"
            ) {
                OutlinedTextField(
                    value = displayNameDraft,
                    onValueChange = { displayNameDraft = it },
                    label = { Text("Ekosistem Görünen Adı") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = authRepo.updateProfile(session, displayNameDraft, Locale.getDefault().language)
                                statusBanner = when (res) {
                                    is AccountOpResult.Success -> res.noticeTr ?: "Profil güncellendi ✓"
                                    else -> extractOpError(res)
                                }
                                busy = false
                                uiTick++
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                    ) { Text("Profili Güncelle", fontSize = 12.sp) }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = authRepo.listDevices(session)
                                if (res is AccountOpResult.Success) {
                                    devices = res.data
                                    statusBanner = "${res.data.size} bağlı RAVNEX Clip cihazı listelendi."
                                } else {
                                    statusBanner = extractOpError(res)
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Cihazları Yenile", fontSize = 12.sp) }
                }
                if (devices.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    devices.take(5).forEach { dev ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${dev.deviceName} (v${dev.appVersion})${if (dev.isRevoked) " · İptal" else ""}",
                                color = RavnexColors.TextSecondary,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (!dev.isRevoked) {
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        authRepo.revokeDevice(session, dev.deviceId)
                                        val refreshed = authRepo.listDevices(session)
                                        if (refreshed is AccountOpResult.Success) devices = refreshed.data
                                    }
                                }) { Text("Kaldır", fontSize = 10.sp) }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val res = authRepo.signOut(session.accessToken)
                                RavnexSyncJobService.cancel(context)
                                devices = emptyList()
                                statusBanner = if (res is AccountOpResult.Success) res.noticeTr else extractOpError(res)
                                busy = false
                                uiTick++
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Oturumu Kapat", fontSize = 12.sp) }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = { showDeleteDialog = true },
                        modifier = Modifier.weight(1f)
                    ) { Text("Hesabı Sil", fontSize = 12.sp, color = RavnexColors.Error) }
                }
            }

            // 4. OFFLINE-FIRST CLOUD SYNC SETTINGS & STATUS
            SectionCard(
                title = appStr(R.string.v5_sync_section_title),
                subtitle = "Bekleyen kuyruk: $outboxCount işlem · Çakışma: ${conflicts.size} · Son onay: ${formatAckTime(lastAckMs)}"
            ) {
                SyncToggleRow("Bulut Senkronizasyonu (Varsayılan KAPALI)", syncPrefs.syncEnabled) { on ->
                    syncPrefs = syncPrefs.copy(syncEnabled = on)
                    syncEngine.savePreferences(syncPrefs)
                    if (on && !syncPrefs.allCloudOff) RavnexSyncJobService.schedule(context, syncPrefs.wifiOnly)
                    else RavnexSyncJobService.cancel(context)
                    uiTick++
                }
                SyncToggleRow("Yalnızca Wi-Fi Üzerinden Senkronize Et", syncPrefs.wifiOnly) { on ->
                    syncPrefs = syncPrefs.copy(wifiOnly = on)
                    syncEngine.savePreferences(syncPrefs)
                    if (syncPrefs.syncEnabled && !syncPrefs.allCloudOff) RavnexSyncJobService.schedule(context, on)
                }
                SyncToggleRow("Ayarlar, Presetler ve Marka Profilleri", syncPrefs.syncPreferences) { on ->
                    syncPrefs = syncPrefs.copy(syncPreferences = on, syncPresets = on, syncBrandProfiles = on)
                    syncEngine.savePreferences(syncPrefs)
                }
                SyncToggleRow("Proje Dizini, Klip Metadatası ve Yayın Taslakları", syncPrefs.syncProjectsAndClipMetadata) { on ->
                    syncPrefs = syncPrefs.copy(syncProjectsAndClipMetadata = on, syncPublicationDrafts = on)
                    syncEngine.savePreferences(syncPrefs)
                }
                SyncToggleRow("Ayrı Onay: Ham Transkript Metinleri (KAPALI)", syncPrefs.optInRawTranscripts) { on ->
                    syncPrefs = syncPrefs.copy(optInRawTranscripts = on)
                    syncEngine.savePreferences(syncPrefs)
                }
                SyncToggleRow("Ayrı Onay: Küçük Özel Varlıklar ≤5 MB (Logo/Kapak)", syncPrefs.optInSmallPrivateAssets) { on ->
                    syncPrefs = syncPrefs.copy(optInSmallPrivateAssets = on)
                    syncEngine.savePreferences(syncPrefs)
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !busy && syncPrefs.syncEnabled && !syncPrefs.allCloudOff,
                    onClick = {
                        scope.launch {
                            busy = true
                            val validSess = when (val ensured = authRepo.ensureValidSession()) {
                                is AccountOpResult.Success -> ensured.data
                                else -> {
                                    statusBanner = extractOpError(ensured)
                                    busy = false
                                    return@launch
                                }
                            }
                            val summary = syncEngine.syncNow(validSess)
                            quotaPaused = summary.pausedByQuotaOrProject
                            statusBanner = summary.statusMessageTr
                            busy = false
                            uiTick++
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = RavnexColors.Accent)
                ) { Text("Şimdi Senkronize Et", fontSize = 12.sp) }
            }

            // 5. EXPLICIT CONFLICT RESOLVER (ZERO BLIND LAST-WRITE-WINS!)
            if (conflicts.isNotEmpty()) {
                SectionCard(
                    title = "Senkronizasyon Çakışmaları (${conflicts.size})",
                    subtitle = "Aynı alan iki cihazda farklı düzenlendi. Veriniz sessizce ezilmedi — tercihinizi seçin:"
                ) {
                    conflicts.forEach { cfl ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "${cfl.entityType.labelTr} · ${cfl.entityId} (Alanlar: ${cfl.conflictingFields.joinToString(", ")})",
                                color = RavnexColors.Warning,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = {
                                        syncEngine.resolveConflict(session.userId, cfl.conflictId, ConflictResolutionStrategy.KEEP_LOCAL)
                                        statusBanner = "Yerel sürüm seçildi ve kuyruğa eklendi ✓"
                                        uiTick++
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Yereli Tut", fontSize = 10.sp) }
                                OutlinedButton(
                                    onClick = {
                                        syncEngine.resolveConflict(session.userId, cfl.conflictId, ConflictResolutionStrategy.KEEP_REMOTE)
                                        statusBanner = "Bulut sürümü kabul edildi ✓"
                                        uiTick++
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Bulutu Tut", fontSize = 10.sp) }
                                OutlinedButton(
                                    onClick = {
                                        syncEngine.resolveConflict(session.userId, cfl.conflictId, ConflictResolutionStrategy.KEEP_BOTH)
                                        statusBanner = "İki sürüm de kopya ile korundu ✓"
                                        uiTick++
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("İkisini Koru", fontSize = 10.sp) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = RavnexColors.TextPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = RavnexColors.Accent)
        )
    }
}

private fun buildGuestMigrationSummary(context: Context): GuestMigrationSummary {
    val guest = LocalAccountStore.getOrCreateProfile(context)
    val jobs = runCatching { JobHistoryStore.loadHistory(context).size }.getOrDefault(0)
    val styles = runCatching { SubtitleStyleStore(context).listCustomPresets().size }.getOrDefault(0)
    val prodPresets = runCatching { ProductionPresetStore.listCustomPresets(context).size }.getOrDefault(0)
    val brands = runCatching { BrandProfileStore.loadAll(context).first.size }.getOrDefault(0)
    return GuestMigrationSummary(
        guestId = guest.guestId,
        jobsCount = jobs,
        customSubtitlePresetsCount = styles,
        customProductionPresetsCount = prodPresets,
        brandProfilesCount = brands,
        hasStudioPreferences = true
    )
}

private fun enqueueSafeGuestMetadataSnapshot(
    context: Context,
    syncEngine: RavnexSyncEngine,
    ownerUid: String
) {
    val cfg = StudioPreferencesStore.load(context)
    val prefPayload = JSONObject()
        .put("resolution", cfg.resolution.name)
        .put("fps", cfg.fps.name)
        .put("aspectRatio", cfg.outputAspectRatios.firstOrNull()?.name ?: "VERTICAL_9_16")
        .put("targetPlatform", cfg.targetPlatform.name)
        .put("cropMode", cfg.cropMode.name)
        .put("subtitlePosition", cfg.subtitleStyle.position.name)
    runCatching { syncEngine.enqueueUpsert(ownerUid, SyncEntityType.APP_PREFERENCES, "studio_prefs_main", prefPayload) }

    BrandProfileStore.loadAll(context).first.take(20).forEach { brand ->
        val bp = JSONObject()
            .put("name", brand.name)
            .put("tone", brand.toneTr)
            .put("ctaText", brand.ctaText)
        runCatching { syncEngine.enqueueUpsert(ownerUid, SyncEntityType.BRAND_PROFILE, brand.id, bp) }
    }
}

private fun formatAckTime(ms: Long): String {
    if (ms <= 0L) return "Henüz yok"
    return SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(ms))
}

private fun extractOpError(res: AccountOpResult<*>): String = when (res) {
    is AccountOpResult.NotProvisioned -> res.reasonTr
    is AccountOpResult.Unauthorized -> res.reasonTr
    is AccountOpResult.RateLimitedOrQuota -> res.reasonTr
    is AccountOpResult.ProjectPaused -> res.reasonTr
    is AccountOpResult.ValidationError -> res.reasonTr
    is AccountOpResult.NetworkError -> res.reasonTr
    is AccountOpResult.Success -> res.noticeTr ?: "Tamamlandı"
}

private fun generatePkceBundle(): Triple<String, String, String> {
    val rng = SecureRandom()
    val vBytes = ByteArray(32).also { rng.nextBytes(it) }
    val sBytes = ByteArray(16).also { rng.nextBytes(it) }
    val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(vBytes)
    val state = Base64.getUrlEncoder().withoutPadding().encodeToString(sBytes)
    val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
    val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    return Triple(verifier, challenge, state)
}
