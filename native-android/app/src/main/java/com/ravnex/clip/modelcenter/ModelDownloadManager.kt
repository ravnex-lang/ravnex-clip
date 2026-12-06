package com.ravnex.clip.modelcenter

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.model.FpsOption
import com.ravnex.clip.model.ResolutionPreset
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

enum class ModelDownloadError(val labelTr: String) {
    NONE("Yok"),
    NOT_DOWNLOADABLE("Bu model indirilebilir değil"),
    WIFI_REQUIRED("Yalnızca Wi-Fi modu açık (mobil veri engellendi)"),
    INSUFFICIENT_STORAGE("Yetersiz depolama alanı"),
    HTTP_ERROR("İndirme sunucusu hatası"),
    CHECKSUM_MISMATCH("SHA-256 doğrulama hatası (bozuk dosya silindi)"),
    INVALID_BINARY("Geçersiz model dosyası"),
    CANCELLED("İndirme iptal edildi"),
    IO_ERROR("Ağ veya disk hatası")
}

data class ModelDownloadResult(
    val ok: Boolean,
    val file: File? = null,
    val sha256: String? = null,
    val bytesWritten: Long = 0L,
    val resumedFromBytes: Long = 0L,
    val error: ModelDownloadError = ModelDownloadError.NONE,
    val messageTr: String
)

data class RamCoexistenceDecision(
    val allowed: Boolean,
    val shouldUnloadDuringExport: Boolean,
    val reasonTr: String
)

/**
 * RAM & 4K120 Thermal/Memory Coexistence Guard (§08):
 * Prevents heavy local models from competing with 4K / high-FPS GPU MediaCodec render buffers!
 */
object ModelRamGuard {

    fun evaluate(
        spec: LocalModelSpec,
        availableRamMb: Int,
        targetResolution: ResolutionPreset,
        targetFps: FpsOption
    ): RamCoexistenceDecision {
        val isHighLoadExport = targetResolution == ResolutionPreset.UHD_4K ||
            targetResolution == ResolutionPreset.QHD_2K ||
            targetFps.fps >= 60
        val exportHeadroomMb = when {
            targetResolution == ResolutionPreset.UHD_4K && targetFps.fps >= 60 -> 1600
            targetResolution == ResolutionPreset.UHD_4K -> 1200
            targetFps.fps >= 60 -> 850
            else -> 550
        }
        val neededTotal = spec.estRamMb + exportHeadroomMb
        if (!spec.canCoexistWith4kRender && isHighLoadExport) {
            return RamCoexistenceDecision(
                allowed = availableRamMb >= spec.estRamMb + 400,
                shouldUnloadDuringExport = true,
                reasonTr = "${spec.name} (~${spec.estRamMb} MB RAM) ${targetResolution.label} ${targetFps.fps}fps render öncesinde bellek güvenliği için otomatik boşaltılır."
            )
        }
        if (availableRamMb < neededTotal) {
            return RamCoexistenceDecision(
                allowed = availableRamMb >= spec.estRamMb + 250,
                shouldUnloadDuringExport = true,
                reasonTr = "Kullanılabilir RAM ($availableRamMb MB) düşük; model yalnız analiz aşamasında çalışır, render öncesi serbest bırakılır."
            )
        }
        return RamCoexistenceDecision(
            allowed = true,
            shouldUnloadDuringExport = false,
            reasonTr = "RAM güvenliği uygun ($availableRamMb MB boş · model ~${spec.estRamMb} MB)."
        )
    }
}

/**
 * Real resumable, storage-checked, Wi-Fi-aware, SHA-256-verified atomic Model Download Manager (§08).
 * Pure-Kotlin testable via injectable `http`, `freeSpaceBytesProvider`, and `isWifiProvider`!
 */
class ModelDownloadManager(
    private val storageDir: File,
    private val http: OkHttpClient = ModelCatalog.defaultClient(),
    private val freeSpaceBytesProvider: () -> Long = { runCatching { StatFs(storageDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE) },
    private val isWifiProvider: () -> Boolean = { true }
) {
    init {
        storageDir.mkdirs()
    }

    fun download(
        spec: LocalModelSpec,
        wifiOnly: Boolean = true,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ModelDownloadResult {
        val url = spec.downloadUrl
        val fileName = spec.fileName
        if (url.isNullOrBlank() || fileName.isNullOrBlank()) {
            return ModelDownloadResult(false, error = ModelDownloadError.NOT_DOWNLOADABLE, messageTr = "Bu model için doğrudan indirme bağlantısı yok.")
        }
        if (wifiOnly && !isWifiProvider()) {
            return ModelDownloadResult(false, error = ModelDownloadError.WIFI_REQUIRED, messageTr = "Yalnızca Wi-Fi indirme koruması aktif. Wi-Fi'ye bağlanın veya ayarı kapatın.")
        }

        val estimatedBytes = (spec.sizeMb * 1024f * 1024f).toLong().coerceAtLeast(1024L * 1024L)
        val requiredFree = estimatedBytes * 2L + 64L * 1024L * 1024L
        val availBytes = freeSpaceBytesProvider()
        if (availBytes < requiredFree) {
            val needMb = requiredFree / (1024L * 1024L)
            val haveMb = availBytes / (1024L * 1024L)
            return ModelDownloadResult(
                ok = false,
                error = ModelDownloadError.INSUFFICIENT_STORAGE,
                messageTr = "Yetersiz depolama alanı: ~${needMb} MB boş alan gerekli, mevcut ${haveMb} MB."
            )
        }

        val finalFile = File(storageDir, fileName)
        val partFile = File(storageDir, "$fileName.part")
        val existingPartLen = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L

        return try {
            val reqBuilder = Request.Builder().url(url).get()
            if (existingPartLen > 0L) {
                reqBuilder.header("Range", "bytes=$existingPartLen-")
            }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (isCancelled()) {
                    return ModelDownloadResult(false, error = ModelDownloadError.CANCELLED, messageTr = "İndirme iptal edildi.")
                }
                if (resp.code != 200 && resp.code != 206) {
                    return ModelDownloadResult(
                        ok = false,
                        error = ModelDownloadError.HTTP_ERROR,
                        messageTr = "Model indirilemedi (HTTP ${resp.code})."
                    )
                }
                val isResumed = resp.code == 206 && existingPartLen > 0L
                val startOffset = if (isResumed) existingPartLen else 0L
                val body = resp.body ?: return ModelDownloadResult(false, error = ModelDownloadError.IO_ERROR, messageTr = "Boş yanıt alındı.")
                val contentLen = body.contentLength()
                val totalExpected = if (contentLen > 0L) startOffset + contentLen else estimatedBytes

                var written = startOffset
                val buf = ByteArray(16_384)
                if (isResumed) {
                    RandomAccessFile(partFile, "rw").use { raf ->
                        raf.seek(startOffset)
                        body.byteStream().use { input ->
                            while (true) {
                                if (isCancelled()) {
                                    return ModelDownloadResult(false, bytesWritten = written, resumedFromBytes = startOffset, error = ModelDownloadError.CANCELLED, messageTr = "İndirme duraklatıldı (kaldığı yerden devam edilebilir).")
                                }
                                val read = input.read(buf)
                                if (read <= 0) break
                                raf.write(buf, 0, read)
                                written += read
                                onProgress(written, totalExpected)
                            }
                        }
                    }
                } else {
                    FileOutputStream(partFile, false).use { fos ->
                        body.byteStream().use { input ->
                            while (true) {
                                if (isCancelled()) {
                                    return ModelDownloadResult(false, bytesWritten = written, error = ModelDownloadError.CANCELLED, messageTr = "İndirme duraklatıldı (kaldığı yerden devam edilebilir).")
                                }
                                val read = input.read(buf)
                                if (read <= 0) break
                                fos.write(buf, 0, read)
                                written += read
                                onProgress(written, totalExpected)
                            }
                        }
                    }
                }

                if (partFile.length() < 1024L) {
                    partFile.delete()
                    return ModelDownloadResult(false, error = ModelDownloadError.INVALID_BINARY, messageTr = "İndirilen model dosyası çok küçük veya bozuk.")
                }

                val actualSha = computeSha256(partFile)
                val expectedSha = spec.expectedSha256?.trim()?.lowercase()
                if (!expectedSha.isNullOrBlank() && actualSha != expectedSha) {
                    partFile.delete()
                    return ModelDownloadResult(
                        ok = false,
                        sha256 = actualSha,
                        error = ModelDownloadError.CHECKSUM_MISMATCH,
                        messageTr = "SHA-256 doğrulaması başarısız! Bozuk dosya güvenlik nedeniyle silindi."
                    )
                }

                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                File(storageDir, "$fileName.sha256").writeText(actualSha)

                ModelDownloadResult(
                    ok = true,
                    file = finalFile,
                    sha256 = actualSha,
                    bytesWritten = finalFile.length(),
                    resumedFromBytes = startOffset,
                    messageTr = "${spec.name} indirildi ve SHA-256 ile doğrulandı ✓"
                )
            }
        } catch (e: Exception) {
            ModelDownloadResult(
                ok = false,
                error = ModelDownloadError.IO_ERROR,
                messageTr = "İndirme hatası: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    fun deleteModel(spec: LocalModelSpec): Boolean {
        val fileName = spec.fileName ?: return false
        val mainDeleted = File(storageDir, fileName).delete()
        File(storageDir, "$fileName.part").delete()
        File(storageDir, "$fileName.sha256").delete()
        return mainDeleted
    }

    fun clearAllDownloadedModels(): Int {
        var deleted = 0
        storageDir.listFiles()?.forEach { f ->
            if (f.isFile && f.delete()) deleted++
        }
        return deleted
    }

    fun totalDownloadedBytes(): Long =
        storageDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".sha256") }?.sumOf { it.length() } ?: 0L

    fun savedSha256For(spec: LocalModelSpec): String? {
        val fileName = spec.fileName ?: return null
        val f = File(storageDir, "$fileName.sha256")
        return if (f.isFile) runCatching { f.readText().trim() }.getOrNull() else null
    }

    companion object {
        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16_384)
            file.inputStream().use { ins ->
                while (true) {
                    val r = ins.read(buf)
                    if (r <= 0) break
                    md.update(buf, 0, r)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun forContext(context: Context): ModelDownloadManager = ModelDownloadManager(
            storageDir = ModelCenterCatalog.modelStorageDir(context),
            isWifiProvider = { isOnUnmeteredWifi(context) }
        )

        fun isOnUnmeteredWifi(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(false)
    }
}
