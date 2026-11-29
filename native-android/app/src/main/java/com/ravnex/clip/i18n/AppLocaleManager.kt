package com.ravnex.clip.i18n

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * V4.5 Application UI Language Registry (Section 10):
 * Supports System Default + ALL 12 mandatory app languages with native display names,
 * BCP-47 tags, UK/US regional distinction (`en-GB` vs `en-US`), and full RTL flag (`ar`).
 */
enum class AppLanguage(
    val tag: String,
    val nativeLabel: String,
    val isRtl: Boolean = false
) {
    SYSTEM("system", "Sistem / System"),
    TURKISH("tr-TR", "Türkçe"),
    ENGLISH_US("en-US", "English (US)"),
    ENGLISH_GB("en-GB", "English (UK)"),
    CHINESE_SIMPLIFIED("zh-CN", "简体中文"),
    JAPANESE("ja-JP", "日本語"),
    KOREAN("ko-KR", "한국어"),
    RUSSIAN("ru-RU", "Русский"),
    SPANISH("es-ES", "Español"),
    ITALIAN("it-IT", "Italiano"),
    ARABIC("ar", "العربية", isRtl = true),
    GERMAN("de-DE", "Deutsch"),
    FRENCH("fr-FR", "Français");

    companion object {
        val explicitLanguages: List<AppLanguage> = entries.filter { it != SYSTEM }

        fun fromTag(tag: String?): AppLanguage {
            if (tag.isNullOrBlank() || tag.equals("system", ignoreCase = true)) return SYSTEM
            val norm = tag.trim().replace('_', '-')
            return entries.firstOrNull { it.tag.equals(norm, ignoreCase = true) }
                ?: entries.firstOrNull { it != SYSTEM && it.tag.substringBefore('-').equals(norm.substringBefore('-'), ignoreCase = true) }
                ?: SYSTEM
        }
    }
}

/**
 * Reactive, crash-free in-app locale manager:
 *  - Persists user choice in `ravnex_app_locale_v45` across restarts and upgrades.
 *  - Switches UI strings & RTL LayoutDirection LIVE in Compose without killing/recreating the Activity
 *    or cancelling active background render jobs!
 *  - Best-effort syncs Android 13+ system per-app `LocaleManager` when no render job is busy.
 */
object AppLocaleManager {

    private const val PREFS_NAME = "ravnex_app_locale_v45"
    private const val KEY_LANG_TAG = "app_language_tag"

    private val _selectedLanguage = MutableStateFlow(AppLanguage.SYSTEM)
    val selectedLanguage: StateFlow<AppLanguage> = _selectedLanguage.asStateFlow()

    @Volatile
    private var initialized = false

    fun initIfNeeded(context: Context) {
        if (initialized) return
        initialized = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = AppLanguage.fromTag(prefs.getString(KEY_LANG_TAG, AppLanguage.SYSTEM.tag))
        _selectedLanguage.value = saved
    }

    fun getPersistedTag(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LANG_TAG, AppLanguage.SYSTEM.tag) ?: AppLanguage.SYSTEM.tag
    }

    fun setLanguage(context: Context, language: AppLanguage, allowSystemLocaleSync: Boolean = true) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG_TAG, language.tag)
            .apply()
        _selectedLanguage.value = language
        if (allowSystemLocaleSync && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val lm = appCtx.getSystemService(LocaleManager::class.java)
                val list = if (language == AppLanguage.SYSTEM) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(language.tag)
                }
                lm?.applicationLocales = list
            }
        }
    }

    fun resolveEffectiveLanguage(language: AppLanguage, systemLocale: Locale = Locale.getDefault()): AppLanguage {
        if (language != AppLanguage.SYSTEM) return language
        val sysTag = systemLocale.toLanguageTag()
        return AppLanguage.fromTag(sysTag).takeIf { it != AppLanguage.SYSTEM } ?: AppLanguage.TURKISH
    }

    fun createLocalizedContext(base: Context, language: AppLanguage): Context {
        val effective = resolveEffectiveLanguage(language)
        val locale = Locale.forLanguageTag(effective.tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}

val LocalLocalizedContext = compositionLocalOf<Context> {
    error("LocalLocalizedContext not provided")
}

@Composable
fun ProvideRavnexLocale(
    language: AppLanguage,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val effective = AppLocaleManager.resolveEffectiveLanguage(language)
    val localizedCtx = androidx.compose.runtime.remember(baseContext, effective) {
        AppLocaleManager.createLocalizedContext(baseContext, effective)
    }
    val layoutDir = if (effective.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(
        LocalLocalizedContext provides localizedCtx,
        LocalLayoutDirection provides layoutDir,
        content = content
    )
}

@Composable
fun appStr(@StringRes id: Int, vararg args: Any): String {
    val ctx = LocalLocalizedContext.current
    return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
}
