package com.ravnex.clip.storage

import android.content.Context
import android.net.Uri
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.subtitle.SavedSubtitlePreset
import com.ravnex.clip.subtitle.SubtitleStyleStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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

/**
 * Safe Migration Backup & Restore Manager (V3 Section 3):
 *  - Exports & imports user Job History, Clip Metadata, SEO packages, Subtitles, and Custom Subtitle Presets.
 *  - STRICTLY EXCLUDES API keys and OAuth tokens (NEVER exports plaintext secrets!).
 *  - Clearly discloses that Android KeyStore-bound encrypted API keys cannot migrate across
 *    differently-signed APK reinstalls and must be re-entered once after fresh-signature install.
 */
object BackupRestoreManager {

    private const val BACKUP_SCHEMA_VERSION = 3

    fun buildBackupJson(
        jobs: List<JobRecord>,
        customPresets: List<SavedSubtitlePreset>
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
            .put("securityNotice", "API anahtarlari guvenlik geregi yedek dosyasina DAHIL EDILMEZ.")
            .put("jobs", jobsArr)
            .put("customSubtitlePresets", presetsArr)
        return root.toString(2)
    }

    fun exportBackupFile(context: Context): BackupExportSummary {
        val jobs = JobHistoryStore.loadHistory(context)
        val presets = SubtitleStyleStore(context).listCustomPresets()
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(outDir, "ravnex_clip_backup_v3_${System.currentTimeMillis()}.json")
        file.writeText(buildBackupJson(jobs, presets), Charsets.UTF_8)
        return BackupExportSummary(file, jobs.size, presets.size)
    }

    fun parseBackupJson(rawJson: String): Pair<List<JobRecord>, List<SavedSubtitlePreset>> {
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
        return jobs to presets
    }

    fun restoreFromUri(context: Context, uri: Uri): BackupRestoreSummary {
        val raw = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("Yedek dosyası okunamadı.")
        return restoreFromJson(context, raw)
    }

    fun restoreFromJson(context: Context, rawJson: String): BackupRestoreSummary {
        val (jobs, presets) = parseBackupJson(rawJson)
        val styleStore = SubtitleStyleStore(context)
        presets.forEach { p -> styleStore.saveCustomPreset(p.name, p.style) }
        jobs.reversed().forEach { j -> JobHistoryStore.saveJobRecord(context, j) }
        return BackupRestoreSummary(
            restoredJobs = jobs.size,
            restoredStyles = presets.size,
            noteTr = "${jobs.size} iş geçmişi ve ${presets.size} özel altyazı stili geri yüklendi ✓ (API anahtarları güvenlik nedeniyle yedeklenmez; gerekirse Hesaplar'dan tekrar girin)."
        )
    }
}
