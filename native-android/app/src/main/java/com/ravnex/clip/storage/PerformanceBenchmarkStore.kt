package com.ravnex.clip.storage

import android.content.Context
import android.os.Build
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real per-run production performance & thermal telemetry snapshot (A13).
 * Contains ZERO API keys, ZERO raw tokens, and ZERO private media file paths so it can be safely exported/shared!
 */
data class PipelineBenchmarkRecord(
    val runId: String,
    val recordedAtMs: Long,
    val appVersion: String,
    val sourceDurationSec: Int,
    val sourceResolutionLabel: String,
    val outputResolutionLabel: String,
    val clipCountProduced: Int,
    val asrMs: Long = 0L,
    val audioAnalysisMs: Long = 0L,
    val cropVisionMs: Long = 0L,
    val gpuEncodeMs: Long = 0L,
    val seoCoverMs: Long = 0L,
    val totalMs: Long = 0L,
    val asrCacheHit: Boolean = false,
    val audioCacheHit: Boolean = false,
    val peakHeapMb: Int = 0,
    val thermalStatusLabel: String = "UNKNOWN",
    val droppedFrames: Int = 0,
    val duplicateFrames: Int = 0,
    val vadBackend: String = "Deterministic-Energy-VAD",
    val asdBackend: String = "Not-Run"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("runId", runId)
        put("recordedAtMs", recordedAtMs)
        put("appVersion", appVersion)
        put("sourceDurationSec", sourceDurationSec)
        put("sourceResolutionLabel", sourceResolutionLabel)
        put("outputResolutionLabel", outputResolutionLabel)
        put("clipCountProduced", clipCountProduced)
        put("asrMs", asrMs)
        put("audioAnalysisMs", audioAnalysisMs)
        put("cropVisionMs", cropVisionMs)
        put("gpuEncodeMs", gpuEncodeMs)
        put("seoCoverMs", seoCoverMs)
        put("totalMs", totalMs)
        put("asrCacheHit", asrCacheHit)
        put("audioCacheHit", audioCacheHit)
        put("peakHeapMb", peakHeapMb)
        put("thermalStatusLabel", thermalStatusLabel)
        put("droppedFrames", droppedFrames)
        put("duplicateFrames", duplicateFrames)
        put("vadBackend", vadBackend)
        put("asdBackend", asdBackend)
    }

    companion object {
        fun fromJson(o: JSONObject): PipelineBenchmarkRecord = PipelineBenchmarkRecord(
            runId = o.optString("runId", ""),
            recordedAtMs = o.optLong("recordedAtMs", 0L),
            appVersion = o.optString("appVersion", "4.9.2"),
            sourceDurationSec = o.optInt("sourceDurationSec", 0),
            sourceResolutionLabel = o.optString("sourceResolutionLabel", ""),
            outputResolutionLabel = o.optString("outputResolutionLabel", ""),
            clipCountProduced = o.optInt("clipCountProduced", 0),
            asrMs = o.optLong("asrMs", 0L),
            audioAnalysisMs = o.optLong("audioAnalysisMs", 0L),
            cropVisionMs = o.optLong("cropVisionMs", 0L),
            gpuEncodeMs = o.optLong("gpuEncodeMs", 0L),
            seoCoverMs = o.optLong("seoCoverMs", 0L),
            totalMs = o.optLong("totalMs", 0L),
            asrCacheHit = o.optBoolean("asrCacheHit", false),
            audioCacheHit = o.optBoolean("audioCacheHit", false),
            peakHeapMb = o.optInt("peakHeapMb", 0),
            thermalStatusLabel = o.optString("thermalStatusLabel", "UNKNOWN"),
            droppedFrames = o.optInt("droppedFrames", 0),
            duplicateFrames = o.optInt("duplicateFrames", 0),
            vadBackend = o.optString("vadBackend", "Deterministic-Energy-VAD"),
            asdBackend = o.optString("asdBackend", "Not-Run")
        )
    }
}

data class BenchmarkSummaryStats(
    val totalRuns: Int,
    val avgTotalSec: Double,
    val avgGpuEncodeSec: Double,
    val asrCacheHitRatePct: Int,
    val maxPeakHeapMb: Int,
    val lastThermalStatus: String
)

/**
 * Local bounded ring-buffer telemetry store for RAVNEX Clip performance benchmarking (A13).
 * Keeps the last 25 sanitized run records in SharedPreferences and supports clean JSON export.
 */
object PerformanceBenchmarkStore {

    private const val PREFS_NAME = "ravnex_perf_benchmarks_v1"
    private const val KEY_RECORDS = "records_json"
    private const val MAX_RECORDS = 25

    fun capturePeakHeapMb(): Int {
        val rt = Runtime.getRuntime()
        val usedBytes = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        return (usedBytes / (1024L * 1024L)).toInt()
    }

    fun captureThermalStatus(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "API<29"
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "UNKNOWN"
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "NONE (Serin)"
                PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT (Hafif)"
                PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE (Orta)"
                PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE (Sıcak)"
                PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
                else -> "UNKNOWN"
            }
        }.getOrDefault("UNKNOWN")
    }

    fun record(context: Context, entry: PipelineBenchmarkRecord) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = loadAll(context).toMutableList()
            existing.removeAll { it.runId == entry.runId }
            existing.add(0, entry)
            val trimmed = existing.take(MAX_RECORDS)
            val arr = JSONArray()
            trimmed.forEach { arr.put(it.toJson()) }
            prefs.edit().putString(KEY_RECORDS, arr.toString()).apply()
        }
    }

    fun loadAll(context: Context): List<PipelineBenchmarkRecord> = runCatching {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_RECORDS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { PipelineBenchmarkRecord.fromJson(it) } }
    }.getOrDefault(emptyList())

    fun clear(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().remove(KEY_RECORDS).apply()
        }
    }

    /** Pure-Kotlin rolling summary aggregator (100% JVM unit-testable!). */
    fun summarize(records: List<PipelineBenchmarkRecord>): BenchmarkSummaryStats {
        if (records.isEmpty()) {
            return BenchmarkSummaryStats(0, 0.0, 0.0, 0, 0, "Veri yok")
        }
        val avgTotal = records.map { it.totalMs }.average() / 1000.0
        val avgGpu = records.map { it.gpuEncodeMs }.average() / 1000.0
        val cacheHits = records.count { it.asrCacheHit }
        val hitPct = ((cacheHits * 100.0) / records.size).toInt().coerceIn(0, 100)
        val maxHeap = records.maxOfOrNull { it.peakHeapMb } ?: 0
        val lastThermal = records.first().thermalStatusLabel
        return BenchmarkSummaryStats(
            totalRuns = records.size,
            avgTotalSec = avgTotal,
            avgGpuEncodeSec = avgGpu,
            asrCacheHitRatePct = hitPct,
            maxPeakHeapMb = maxHeap,
            lastThermalStatus = lastThermal
        )
    }

    /** Builds a strictly sanitized (zero secrets, zero file paths) diagnostic JSON report for export/clipboard. */
    fun buildSanitizedExportJson(records: List<PipelineBenchmarkRecord>): String {
        val summary = summarize(records)
        return JSONObject().apply {
            put("format", "ravnex-clip-performance-telemetry")
            put("schemaVersion", 1)
            put("exportedAtMs", System.currentTimeMillis())
            put("privacyNote", "Sıfır API anahtarı, sıfır OAuth belirteci, sıfır özel dosya yolu.")
            put("summary", JSONObject().apply {
                put("totalRuns", summary.totalRuns)
                put("avgTotalSec", "%.2f".format(summary.avgTotalSec))
                put("avgGpuEncodeSec", "%.2f".format(summary.avgGpuEncodeSec))
                put("asrCacheHitRatePct", summary.asrCacheHitRatePct)
                put("maxPeakHeapMb", summary.maxPeakHeapMb)
                put("lastThermalStatus", summary.lastThermalStatus)
            })
            put("runs", JSONArray().apply { records.forEach { put(it.toJson()) } })
        }.toString(2)
    }
}
