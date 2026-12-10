package cl.hauslink.hawidget.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.atomic.AtomicBoolean

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ha_widget_settings"
)

data class AppSettings(
    val haLocalUrl: String = SettingsStore.DEFAULT_HA_LOCAL_URL,
    val haExternalUrl: String = SettingsStore.DEFAULT_HA_EXTERNAL_URL,
    val haToken: String = "",
    val dashboardLocalUrl: String = SettingsStore.DEFAULT_DASHBOARD_LOCAL_URL,
    val dashboardExternalUrl: String = SettingsStore.DEFAULT_DASHBOARD_EXTERNAL_URL,
) {
    val hasDashboardUrl: Boolean
        get() = dashboardLocalUrl.isNotBlank() || dashboardExternalUrl.isNotBlank()

    val hasHaUrl: Boolean
        get() = haLocalUrl.isNotBlank() || haExternalUrl.isNotBlank()
}

class SettingsStore(private val context: Context) {

    private object Keys {
        val HA_LOCAL_URL = stringPreferencesKey("ha_local_url")
        val HA_EXTERNAL_URL = stringPreferencesKey("ha_external_url")
        val HA_TOKEN = stringPreferencesKey("ha_token")
        val DASHBOARD_LOCAL_URL = stringPreferencesKey("dashboard_local_url")
        val DASHBOARD_EXTERNAL_URL = stringPreferencesKey("dashboard_external_url")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            haLocalUrl = normalizeUrl(prefs[Keys.HA_LOCAL_URL].orEmpty())
                .ifBlank { DEFAULT_HA_LOCAL_URL },
            haExternalUrl = normalizeUrl(prefs[Keys.HA_EXTERNAL_URL].orEmpty())
                .ifBlank { DEFAULT_HA_EXTERNAL_URL },
            haToken = prefs[Keys.HA_TOKEN].orEmpty(),
            dashboardLocalUrl = resolveDashboardLocalUrl(prefs[Keys.DASHBOARD_LOCAL_URL]),
            dashboardExternalUrl = normalizeUrl(prefs[Keys.DASHBOARD_EXTERNAL_URL].orEmpty())
                .ifBlank { DEFAULT_DASHBOARD_EXTERNAL_URL },
        )
    }

    suspend fun getSettings(): AppSettings {
        if (defaultsMigrated.compareAndSet(false, true)) {
            runCatching { migrateLegacyDefaultsIfNeeded() }
                .onFailure { defaultsMigrated.set(false) }
        }
        return settingsFlow.first()
    }

    suspend fun migrateLegacyDefaultsIfNeeded() {
        context.dataStore.edit { prefs ->
            val currentHaLocal = normalizeUrl(prefs[Keys.HA_LOCAL_URL].orEmpty())
            if (currentHaLocal.isBlank()) {
                prefs[Keys.HA_LOCAL_URL] = DEFAULT_HA_LOCAL_URL
            }

            val currentHaExternal = normalizeUrl(prefs[Keys.HA_EXTERNAL_URL].orEmpty())
            if (currentHaExternal.isBlank()) {
                prefs[Keys.HA_EXTERNAL_URL] = DEFAULT_HA_EXTERNAL_URL
            }

            val currentDashLocal = normalizeUrl(prefs[Keys.DASHBOARD_LOCAL_URL].orEmpty())
            if (currentDashLocal.isBlank() ||
                currentDashLocal.equals(DEFAULT_HA_LOCAL_URL, ignoreCase = true)
            ) {
                prefs[Keys.DASHBOARD_LOCAL_URL] = DEFAULT_DASHBOARD_LOCAL_URL
            }

            val currentDashExternal = normalizeUrl(prefs[Keys.DASHBOARD_EXTERNAL_URL].orEmpty())
            if (currentDashExternal.isBlank()) {
                prefs[Keys.DASHBOARD_EXTERNAL_URL] = DEFAULT_DASHBOARD_EXTERNAL_URL
            }
        }
    }

    suspend fun saveSettings(settings: AppSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.HA_LOCAL_URL] = normalizeUrl(settings.haLocalUrl)
                .ifBlank { DEFAULT_HA_LOCAL_URL }
            prefs[Keys.HA_EXTERNAL_URL] = normalizeUrl(settings.haExternalUrl)
                .ifBlank { DEFAULT_HA_EXTERNAL_URL }
            prefs[Keys.HA_TOKEN] = settings.haToken.trim()
            prefs[Keys.DASHBOARD_LOCAL_URL] = resolveDashboardLocalUrl(settings.dashboardLocalUrl)
            prefs[Keys.DASHBOARD_EXTERNAL_URL] = normalizeUrl(settings.dashboardExternalUrl)
                .ifBlank { DEFAULT_DASHBOARD_EXTERNAL_URL }
        }
    }

    private fun resolveDashboardLocalUrl(raw: String?): String {
        val cleaned = normalizeUrl(raw.orEmpty())
        return if (cleaned.isEmpty() || cleaned.equals(DEFAULT_HA_LOCAL_URL, ignoreCase = true)) {
            DEFAULT_DASHBOARD_LOCAL_URL
        } else {
            cleaned
        }
    }

    private fun normalizeUrl(raw: String): String = raw.trim().trimEnd('/')

    companion object {
        const val DEFAULT_HA_LOCAL_URL = "http://192.168.3.245"
        const val DEFAULT_HA_EXTERNAL_URL = "https://ha.hauslink.cl"
        const val DEFAULT_DASHBOARD_LOCAL_URL = "http://192.168.3.245/local/tablet/index.html"
        const val DEFAULT_DASHBOARD_EXTERNAL_URL = "https://ha.hauslink.cl/local/tablet/index.html"

        private val defaultsMigrated = AtomicBoolean(false)
    }
}
