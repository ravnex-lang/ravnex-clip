package com.ravnex.clip.storage

import android.content.Context
import com.ravnex.clip.ai.ModelCatalogParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * V4.5 Safe Local Diagnostic Log Store:
 *  - Keeps an atomic capped ring-buffer of real runtime errors & pipeline events (<= 120 lines).
 *  - Strictly masks API keys, Bearer tokens, and OAuth secrets via [ModelCatalogParser.redactSecrets]
 *    and strips absolute private file paths before persisting.
 */
object DiagnosticLogStore {

    private const val FILE_NAME = "ravnex_diagnostics.log"
    private const val MAX_LINES = 120
    private val lock = Any()
    private val FILE_PATH_REGEX = Regex("""/(?:storage|sdcard|data|mnt)/[^\s"'()]+""")

    fun sanitize(raw: String): String {
        val redacted = ModelCatalogParser.redactSecrets(raw)
        return FILE_PATH_REGEX.replace(redacted) { m ->
            val seg = m.value.substringAfterLast('/')
            if (seg.isNotBlank()) "[path]/$seg" else "[path]"
        }.replace(Regex("""[\r\n]+"""), " ").trim().take(420)
    }

    fun append(context: Context?, tag: String, message: String, error: Throwable? = null) =
        record(context, tag, message, error)

    fun record(context: Context?, tag: String, message: String, error: Throwable? = null) {
        if (context == null) return
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val errDetail = error?.let { e ->
            val topFrame = e.stackTrace.firstOrNull()?.let { "${it.className.substringAfterLast('.')}:${it.lineNumber}" }.orEmpty()
            " | ${e.javaClass.simpleName}: ${e.message.orEmpty()} @ $topFrame"
        }.orEmpty()
        val line = "[$ts] [$tag] ${sanitize(message + errDetail)}"
        synchronized(lock) {
            runCatching {
                val file = File(context.applicationContext.filesDir, FILE_NAME)
                val existing = if (file.exists()) file.readLines(Charsets.UTF_8) else emptyList()
                val updated = (existing + line).takeLast(MAX_LINES)
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(updated.joinToString("\n"), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(updated.joinToString("\n"), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    fun readAll(context: Context): String = synchronized(lock) {
        runCatching {
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            if (file.exists()) file.readText(Charsets.UTF_8) else ""
        }.getOrDefault("")
    }

    fun clear(context: Context) = synchronized(lock) {
        runCatching { File(context.applicationContext.filesDir, FILE_NAME).delete() }
    }

    fun exportRedactedLogFile(context: Context): File {
        val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(outDir, "ravnex_diagnostics_redacted_${System.currentTimeMillis()}.txt")
        val content = readAll(context).ifBlank { "Henüz hata veya olay kaydı bulunmuyor." }
        outFile.writeText(
            "RAVNEX Clip V4.5 Redacted Diagnostics (Zero API Keys / Zero Private Paths)\n" +
                "========================================================================\n" +
                content + "\n",
            Charsets.UTF_8
        )
        return outFile
    }
}
