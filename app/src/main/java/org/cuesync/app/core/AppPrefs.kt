package org.cuesync.app.core

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import android.os.LocaleList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class AppConfig(
    val languageCode: String = AppPrefs.LANG_EN,
    val languageSelected: Boolean = false,
    val relayUrl: String = ""
)

object AppPrefs {
    const val LANG_EN = "en"
    const val LANG_RU = "ru"

    private const val PREFS_NAME = "cuesync_prefs"
    private const val KEY_LANG_CODE = "language_code"
    private const val KEY_LANG_SELECTED = "language_selected"
    private const val KEY_RELAY_URL = "relay_url"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _config = MutableStateFlow(AppConfig())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    fun init(context: Context) {
        val sp = prefs ?: context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .also { prefs = it }
        _config.value = readConfig(sp)
    }

    private fun readConfig(sp: SharedPreferences): AppConfig {
        val lang = sp.getString(KEY_LANG_CODE, LANG_EN)
            ?.takeIf { it == LANG_EN || it == LANG_RU }
            ?: LANG_EN
        return AppConfig(
            languageCode = lang,
            languageSelected = sp.getBoolean(KEY_LANG_SELECTED, false),
            relayUrl = sp.getString(KEY_RELAY_URL, "") ?: ""
        )
    }

    fun getSavedLanguage(context: Context): String {
        val sp = prefs ?: context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getString(KEY_LANG_CODE, LANG_EN)
            ?.takeIf { it == LANG_EN || it == LANG_RU }
            ?: LANG_EN
    }

    fun setLanguage(context: Context, langCode: String, markSelected: Boolean = true) {
        val normalized = if (langCode == LANG_RU) LANG_RU else LANG_EN
        val sp = prefs ?: context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .also { prefs = it }

        sp.edit()
            .putString(KEY_LANG_CODE, normalized)
            .apply {
                if (markSelected) putBoolean(KEY_LANG_SELECTED, true)
            }
            .commit()

        _config.value = readConfig(sp)
        AppLogger.i("Prefs", "Language saved: $normalized (selected=${_config.value.languageSelected})")
    }

    fun isValidRelayUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.US)
        if (!lower.startsWith("wss://") && !lower.startsWith("ws://")) return false
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return false
        return !uri.host.isNullOrBlank()
    }

    fun setRelayUrl(context: Context, rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!isValidRelayUrl(trimmed)) return false

        val sp = prefs ?: context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .also { prefs = it }

        sp.edit()
            .putString(KEY_RELAY_URL, trimmed)
            .commit()

        _config.value = readConfig(sp)
        AppLogger.i("Prefs", "Relay URL updated: ${trimmed.ifEmpty { "<cleared>" }}")
        return true
    }

    fun wrapContextWithLocale(base: Context): Context {
        val lang = getSavedLanguage(base)
        val locale = Locale.forLanguageTag(lang)
        Locale.setDefault(locale)

        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }
}
