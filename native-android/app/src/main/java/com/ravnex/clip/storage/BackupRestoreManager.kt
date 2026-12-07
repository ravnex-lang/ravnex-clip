package com.ravnex.clip.storage

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.subtitle.SavedSubtitlePreset
import com.ravnex.clip.subtitle.SubtitleStyleStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupExportSummary(
    val file: File,
    val jobCount: Int,
    val customStyleCount: Int
)

data class BackupRestoreSummary(
    val restoredJobs: Int,
    val restoredStyles: Int,
    val noteTr: String
)

data class EncryptedKeyVaultSummary(
    val file: File,
    val providerCount: Int
)

/**
 * V4 Safe Migration Backup & Restore Manager (Section 3):
 *  1. Default Backup (`buildBackupJson` / `exportBackupFile`):
 *     Exports & imports Job History, Multi-Format Clip Metadata, SEO packages, Subtitles, and Custom Subtitle Presets.
 *     STRICTLY EXCLUDES API keys and OAuth tokens (`containsApiKeys = false`, ZERO plaintext secrets!).
 *  2. Optional Opt-In Encrypted API Key Vault (`encryptApiKeysVault` / `decryptApiKeysVault`):
 *     ONLY triggered with explicit user consent + strong user-chosen passphrase (>= 10 chars).
 *     Encrypts strictly with PBKDF2WithHmacSHA256 (120,000 iterations) + random 16B salt + random 12B IV + AES-256-GCM.
 *     NEVER exports plaintext API keys!
 */
object BackupRestoreManager {

    private const val BACKUP_SCHEMA_VERSION = 5
    private const val VAULT_SCHEMA_VERSION = 4
    private const val PBKDF2_ITERATIONS = 120_000
    private const val MIN_PASSPHRASE_LENGTH = 10

    data class ParsedBackupV5(
        val jobs: List<JobRecord>,
        val customPresets: List<SavedSubtitlePreset>,
        val studioConfig: com.ravnex.clip.model.ExportConfig? = null,
        val localProfile: com.ravnex.clip.account.RavnexLocalProfile? = null,
        val appLanguageTag: String? = null,
        val customProductionPresets: List<SavedProductionPreset> = emptyList()
    )

    fun buildBackupJson(
        jobs: List<JobRecord>,
        customPresets: List<SavedSubtitlePreset>,
        studioConfig: com.ravnex.clip.model.ExportConfig? = null,
        localProfile: com.ravnex.clip.account.RavnexLocalProfile? = null,
        appLanguageTag: String? = null,
        customProductionPresets: List<SavedProductionPreset> = emptyList()
    ): String {
        val jobsArr = JSONArray()
        jobs.forEach { jobsArr.put(JobHistoryStore.jobRecordToJson(it)) }

        val presetsArr = JSONArray()
        customPresets.forEach { p ->
            presetsArr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("style", SubtitleStyleStore.toJson(p.style))
            )
        }

        val root = JSONObject()
            .put("schemaVersion", BACKUP_SCHEMA_VERSION)
            .put("exportedAtMs", System.currentTimeMillis())
            .put("containsApiKeys", false)
            .put("securityNotice", "API anahtarlari standart yedek dosyasina DAHIL EDILMEZ. Sifreli anahtar kasasi yalnizca acik kullanici onayi ve guclu parola ile ayri olusturulur.")
            .put("jobs", jobsArr)
            .put("customSubtitlePresets", presetsArr)
        if (customProductionPresets.isNotEmpty()) {
            root.put("customProductionPresets", ProductionPresetStore.toJsonArray(customProductionPresets))
        }
        studioConfig?.let { root.put("studioPreferences", StudioPreferencesStore.toJson(it)) }
        localProfile?.let { root.put("localProfile", it.toJson()) }
        appLanguageTag?.takeIf { it.isNotBlank() }?.let { root.put("appLanguageTag", it) }
        return root.toString(2)
    }

    fun exportBackupFile(context: Context): BackupExportSummary {
        val jobs = JobHistoryStore.loadHistory(context)
        val presets = SubtitleStyleStore(context).listCustomPresets()
        val prodPresets = ProductionPresetStore.listCustomPresets(context)
        val studioCfg = StudioPreferencesStore.load(context)
        val localProfile = com.ravnex.clip.account.LocalAccountStore.getOrCreateProfile(context)
        val langTag = com.ravnex.clip.i18n.AppLocaleManager.getPersistedTag(context)
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(outDir, "ravnex_clip_backup_v49_${System.currentTimeMillis()}.json")
        file.writeText(buildBackupJson(jobs, presets, studioCfg, localProfile, langTag, prodPresets), Charsets.UTF_8)
        return BackupExportSummary(file, jobs.size, presets.size)
    }

    fun parseBackupJson(rawJson: String): Pair<List<JobRecord>, List<SavedSubtitlePreset>> {
        val full = parseBackupJsonV5(rawJson)
        return full.jobs to full.customPresets
    }

    fun parseBackupJsonV5(rawJson: String): ParsedBackupV5 {
        val root = JSONObject(rawJson)
        val jobsArr = root.optJSONArray("jobs") ?: JSONArray()
        val jobs = (0 until jobsArr.length()).mapNotNull { i ->
            runCatching { JobHistoryStore.jobRecordFromJson(jobsArr.getJSONObject(i)) }.getOrNull()
        }
        val presetsArr = root.optJSONArray("customSubtitlePresets") ?: JSONArray()
        val presets = (0 until presetsArr.length()).mapNotNull { i ->
            val o = presetsArr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name", "").trim()
            val styleObj = o.optJSONObject("style") ?: return@mapNotNull null
            if (name.isEmpty()) null else SavedSubtitlePreset(name, SubtitleStyleStore.fromJson(styleObj, name))
        }
        val prodPresets = ProductionPresetStore.fromJsonArray(root.optJSONArray("customProductionPresets"))
        val studioCfg = root.optJSONObject("studioPreferences")?.let {
            runCatching { StudioPreferencesStore.fromJson(it) }.getOrNull()
        }
        val localProfile = root.optJSONObject("localProfile")?.let {
            runCatching { com.ravnex.clip.account.RavnexLocalProfile.fromJson(it) }.getOrNull()
        }
        val langTag = root.optString("appLanguageTag", "").takeIf { it.isNotBlank() }
        return ParsedBackupV5(jobs, presets, studioCfg, localProfile, langTag, prodPresets)
    }

    fun restoreFromUri(context: Context, uri: Uri): BackupRestoreSummary {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("Yedek dosyası okunamadı.")
        return restoreFromJson(context, raw)
    }

    fun restoreFromJson(context: Context, rawJson: String): BackupRestoreSummary {
        val parsed = parseBackupJsonV5(rawJson)
        val styleStore = SubtitleStyleStore(context)
        parsed.customPresets.forEach { p -> styleStore.saveCustomPreset(p.name, p.style) }
        if (parsed.customProductionPresets.isNotEmpty()) {
            ProductionPresetStore.mergeRestoredPresets(context, parsed.customProductionPresets)
        }
        parsed.jobs.reversed().forEach { j -> JobHistoryStore.saveJobRecord(context, j) }
        parsed.studioConfig?.let { StudioPreferencesStore.save(context, it) }
        parsed.localProfile?.let { com.ravnex.clip.account.LocalAccountStore.saveProfile(context, it) }
        parsed.appLanguageTag?.let { tag ->
            com.ravnex.clip.i18n.AppLocaleManager.setLanguage(
                context,
                com.ravnex.clip.i18n.AppLanguage.fromTag(tag),
                allowSystemLocaleSync = false
            )
        }
        val prefsNote = if (parsed.studioConfig != null) " + stüdyo tercihleri" else ""
        val prodNote = if (parsed.customProductionPresets.isNotEmpty()) " + ${parsed.customProductionPresets.size} üretim preseti" else ""
        return BackupRestoreSummary(
            restoredJobs = parsed.jobs.size,
            restoredStyles = parsed.customPresets.size,
            noteTr = "${parsed.jobs.size} iş geçmişi, ${parsed.customPresets.size} özel altyazı stili$prodNote$prefsNote geri yüklendi ✓ (API anahtarları standart yedekte bulunmaz; gerekirse Hesaplar'dan girin veya şifreli kasanızı açın)."
        )
    }

    // --- Optional Opt-In User-Passphrase-Encrypted API Key Vault (PBKDF2 + AES-256-GCM, NEVER plaintext!) ---

    fun encryptApiKeysVault(
        entries: Map<String, String>,
        passphrase: String
    ): String {
        require(passphrase.length >= MIN_PASSPHRASE_LENGTH) {
            "Güvenli anahtar yedekleme parolası en az $MIN_PASSPHRASE_LENGTH karakter olmalıdır."
        }
        require(entries.isNotEmpty()) { "Yedeklenecek kayıtlı API anahtarı bulunamadı." }

        val plainPayload = JSONObject().apply {
            entries.forEach { (k, v) -> if (v.isNotBlank()) put(k, v) }
        }.toString().toByteArray(Charsets.UTF_8)

        val rng = SecureRandom()
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val key = deriveAes256Key(passphrase, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val cipherBytes = cipher.doFinal(plainPayload)

        return JSONObject()
            .put("type", "RAVNEX_ENCRYPTED_KEY_VAULT")
            .put("schemaVersion", VAULT_SCHEMA_VERSION)
            .put("kdf", "PBKDF2WithHmacSHA256")
            .put("iterations", PBKDF2_ITERATIONS)
            .put("cipher", "AES-256-GCM")
            .put("exportedAtMs", System.currentTimeMillis())
            .put("saltB64", encodeB64(salt))
            .put("ivB64", encodeB64(iv))
            .put("ciphertextB64", encodeB64(cipherBytes))
            .toString(2)
    }

    fun decryptApiKeysVault(vaultJson: String, passphrase: String): Map<String, String> {
        require(passphrase.isNotEmpty()) { "Kasa parolası boş olamaz." }
        val root = JSONObject(vaultJson)
        require(root.optString("type") == "RAVNEX_ENCRYPTED_KEY_VAULT") {
            "Geçerli bir RAVNEX şifreli anahtar kasası dosyası değil."
        }
        val iterations = root.optInt("iterations", PBKDF2_ITERATIONS).coerceIn(50_000, 600_000)
        val salt = decodeB64(root.getString("saltB64"))
        val iv = decodeB64(root.getString("ivB64"))
        val cipherBytes = decodeB64(root.getString("ciphertextB64"))
        val key = deriveAes256Key(passphrase, salt, iterations)

        val plainBytes = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(cipherBytes)
        } catch (e: Exception) {
            throw IllegalArgumentException("Kasa açılamadı — parola hatalı veya dosya bozuk.")
        }

        val obj = JSONObject(String(plainBytes, Charsets.UTF_8))
        val out = linkedMapOf<String, String>()
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = obj.optString(k, "").trim()
            if (v.isNotEmpty()) out[k] = v
        }
        return out
    }

    fun exportEncryptedApiKeyVaultFile(context: Context, passphrase: String): EncryptedKeyVaultSummary {
        val store = ApiKeyStore(context)
        val map = linkedMapOf<String, String>()
        for (p in Provider.entries) {
            val k = store.get(p)
            if (!k.isNullOrBlank()) map[p.id] = k
        }
        val customUrl = store.getCustomBaseUrl()
        if (customUrl.isNotBlank()) map["__custom_base_url__"] = customUrl

        val encrypted = encryptApiKeysVault(map, passphrase)
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(outDir, "ravnex_key_vault_encrypted_${System.currentTimeMillis()}.ravnexvault")
        file.writeText(encrypted, Charsets.UTF_8)
        return EncryptedKeyVaultSummary(file, map.keys.count { !it.startsWith("__") })
    }

    fun restoreEncryptedApiKeyVaultFromUri(context: Context, uri: Uri, passphrase: String): Int {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("Şifreli kasa dosyası okunamadı.")
        val entries = decryptApiKeysVault(raw, passphrase)
        val store = ApiKeyStore(context)
        var restored = 0
        for ((id, value) in entries) {
            if (id == "__custom_base_url__") {
                store.setCustomBaseUrl(value)
                continue
            }
            val provider = Provider.entries.firstOrNull { it.id == id } ?: continue
            store.set(provider, value)
            restored++
        }
        return restored
    }

    private fun deriveAes256Key(
        passphrase: String,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val secret = factory.generateSecret(spec).encoded
        return SecretKeySpec(secret, "AES")
    }

    private fun encodeB64(bytes: ByteArray): String = try {
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    } catch (_: Throwable) {
        java.util.Base64.getEncoder().encodeToString(bytes)
    }

    private fun decodeB64(str: String): ByteArray = try {
        Base64.decode(str, Base64.NO_WRAP)
    } catch (_: Throwable) {
        java.util.Base64.getDecoder().decode(str)
    }

    // --- V5 Backup Integrity Hash & ZIP-Bomb / Zip-Slip Safety Guard (preserves schemaVersion == 5) ---

    const val ZIP_MAX_ENTRIES = 64
    const val ZIP_MAX_UNCOMPRESSED_BYTES = 25L * 1024L * 1024L // 25 MiB cap
    const val ZIP_MAX_COMPRESSION_RATIO = 100.0

    fun computeBackupSha256(rawJson: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(rawJson.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun exportSafeZipBackupBundle(backupJson: String, destZip: File): File {
        destZip.parentFile?.mkdirs()
        val sha256 = computeBackupSha256(backupJson)
        val manifest = JSONObject()
            .put("format", "ravnex-clip-backup-zip")
            .put("schemaVersion", BACKUP_SCHEMA_VERSION)
            .put("backupFile", "backup.json")
            .put("backupSha256", sha256)
            .put("containsApiKeys", false)
            .put("createdAtMs", System.currentTimeMillis())
            .toString(2)
        java.util.zip.ZipOutputStream(destZip.outputStream().buffered()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("manifest.json"))
            zos.write(manifest.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("backup.json"))
            zos.write(backupJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return destZip
    }

    /**
     * Safely reads `backup.json` from a ZIP backup bundle with strict ZIP-bomb, zip-slip,
     * entry count, total byte cap, compression ratio, and SHA-256 manifest verification.
     */
    fun readBackupJsonFromZipSafely(
        zipFile: File,
        maxEntries: Int = ZIP_MAX_ENTRIES,
        maxTotalBytes: Long = ZIP_MAX_UNCOMPRESSED_BYTES,
        maxCompressionRatio: Double = ZIP_MAX_COMPRESSION_RATIO
    ): String {
        var entryCount = 0
        var totalUncompressed = 0L
        var manifestJson: String? = null
        var backupJson: String? = null
        val buffer = ByteArray(8192)

        java.util.zip.ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > maxEntries) {
                    throw SecurityException("ZIP güvenlik engeli: çok fazla arşiv girdisi ($entryCount > $maxEntries).")
                }
                val name = entry.name.orEmpty()
                if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains(":")) {
                    throw SecurityException("ZIP yol kaçışı (zip-slip) engellendi: '$name'.")
                }
                if (entry.isDirectory) continue

                val baos = java.io.ByteArrayOutputStream()
                var entryBytes = 0L
                while (true) {
                    val read = zis.read(buffer)
                    if (read <= 0) break
                    entryBytes += read
                    totalUncompressed += read
                    if (totalUncompressed > maxTotalBytes) {
                        throw SecurityException(
                            "ZIP bomba güvenlik engeli: toplam açılan boyut sınırı aşıldı (> ${maxTotalBytes / (1024 * 1024)} MiB)."
                        )
                    }
                    val compSize = entry.compressedSize
                    if (compSize > 0L && entryBytes > 64 * 1024L && (entryBytes.toDouble() / compSize.toDouble()) > maxCompressionRatio) {
                        throw SecurityException("ZIP bomba güvenlik engeli: şüpheli sıkıştırma oranı tespit edildi.")
                    }
                    baos.write(buffer, 0, read)
                }
                when (name) {
                    "manifest.json" -> manifestJson = baos.toString(Charsets.UTF_8.name())
                    "backup.json" -> backupJson = baos.toString(Charsets.UTF_8.name())
                }
                zis.closeEntry()
            }
        }
        val rawBackup = backupJson ?: throw IllegalArgumentException("ZIP yedeğinde 'backup.json' bulunamadı.")
        manifestJson?.let { rawManifest ->
            val mObj = JSONObject(rawManifest)
            val expectedHash = mObj.optString("backupSha256", "").trim()
            if (expectedHash.isNotBlank()) {
                val actualHash = computeBackupSha256(rawBackup)
                if (!expectedHash.equals(actualHash, ignoreCase = true)) {
                    throw SecurityException("Yedek bütünlük doğrulaması başarısız (SHA-256 uyuşmazlığı).")
                }
            }
        }
        return rawBackup
    }
}
