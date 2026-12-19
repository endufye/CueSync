package org.cuesync.app.core

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class AppConfig(
    val languageCode: String = AppPrefs.LANG_EN,
    val languageSelected: Boolean = false,
    val relayUrl: String = AppPrefs.DEFAULT_RELAY_URL
)

object AppPrefs {
    const val LANG_EN = "en"
    const val LANG_RU = "ru"
    const val DEFAULT_RELAY_URL = "wss://endufyex.duckdns.org:8443/ws"
    private const val LEGACY_DEFAULT_RELAY_URL = "wss://app.ficha.website:8443/ws"

    private const val PREFS_NAME = "cuesync_prefs"
    private const val KEY_LANGUAGE = "language_code"
    private const val KEY_LANGUAGE_SELECTED = "language_selected"
    private const val KEY_RELAY_URL = "relay_url"

    private val _config = MutableStateFlow(AppConfig())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lang = normalizeLanguage(sp.getString(KEY_LANGUAGE, LANG_EN))
        val selected = sp.getBoolean(KEY_LANGUAGE_SELECTED, false)
        var relay = sp.getString(KEY_RELAY_URL, DEFAULT_RELAY_URL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_RELAY_URL

        if (relay == LEGACY_DEFAULT_RELAY_URL) {
            relay = DEFAULT_RELAY_URL
            sp.edit().putString(KEY_RELAY_URL, relay).commit()
        }

        _config.value = AppConfig(
            languageCode = lang,
            languageSelected = selected,
            relayUrl = relay
        )
    }

    fun getSavedLanguage(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return normalizeLanguage(sp.getString(KEY_LANGUAGE, LANG_EN))
    }

    fun getRelayUrl(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = sp.getString(KEY_RELAY_URL, DEFAULT_RELAY_URL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_RELAY_URL
        return if (saved == LEGACY_DEFAULT_RELAY_URL) DEFAULT_RELAY_URL else saved
    }

    fun wrapContextWithLocale(base: Context): Context {
        val lang = getSavedLanguage(base)
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val conf = Configuration(base.resources.configuration)
        conf.setLocale(locale)
        return base.createConfigurationContext(conf)
    }

    fun setLanguage(context: Context, languageCode: String, markSelected: Boolean) {
        val normalized = normalizeLanguage(languageCode)
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_LANGUAGE, normalized)
            .putBoolean(KEY_LANGUAGE_SELECTED, markSelected)
            .commit()

        _config.value = _config.value.copy(
            languageCode = normalized,
            languageSelected = markSelected
        )
        AppLogger.i("Prefs", "Language saved: $normalized (selected=$markSelected)")
    }

    fun setRelayUrl(context: Context, rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        val effective = trimmed.ifEmpty { DEFAULT_RELAY_URL }
        val parsed = runCatching { Uri.parse(effective) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase(Locale.US)
        val host = parsed.host?.lowercase(Locale.US)
        if (host.isNullOrBlank()) return false

        val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
        if (scheme != "wss" && !(scheme == "ws" && isLoopback)) {
            return false
        }

        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_RELAY_URL, effective).commit()
        _config.value = _config.value.copy(relayUrl = effective)
        AppLogger.i("Prefs", "Relay URL updated: ${maskUrlForLog(effective)}")
        return true
    }

    fun maskUrlForLog(url: String): String {
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return "<invalid-url>"
        val scheme = parsed.scheme ?: return "<invalid-url>"
        val host = parsed.host ?: return "<invalid-url>"
        val port = if (parsed.port != -1) ":${parsed.port}" else ""
        return "$scheme://$host$port/..."
    }

    private fun normalizeLanguage(code: String?): String =
        if (code.equals(LANG_RU, ignoreCase = true)) LANG_RU else LANG_EN
}
