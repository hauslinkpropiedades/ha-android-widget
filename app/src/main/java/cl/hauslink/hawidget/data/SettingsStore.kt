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

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ha_widget_settings"
)

data class AppSettings(
    val haLocalUrl: String = SettingsStore.DEFAULT_HA_LOCAL_URL,
    val haExternalUrl: String = "",
    val haToken: String = "",
    val dashboardLocalUrl: String = "",
    val dashboardExternalUrl: String = "",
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
            haLocalUrl = prefs[Keys.HA_LOCAL_URL].orEmpty().ifBlank { DEFAULT_HA_LOCAL_URL },
            haExternalUrl = prefs[Keys.HA_EXTERNAL_URL].orEmpty(),
            haToken = prefs[Keys.HA_TOKEN].orEmpty(),
            dashboardLocalUrl = prefs[Keys.DASHBOARD_LOCAL_URL].orEmpty(),
            dashboardExternalUrl = prefs[Keys.DASHBOARD_EXTERNAL_URL].orEmpty(),
        )
    }

    suspend fun getSettings(): AppSettings = settingsFlow.first()

    suspend fun saveSettings(settings: AppSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.HA_LOCAL_URL] = normalizeUrl(settings.haLocalUrl)
            prefs[Keys.HA_EXTERNAL_URL] = normalizeUrl(settings.haExternalUrl)
            prefs[Keys.HA_TOKEN] = settings.haToken.trim()
            prefs[Keys.DASHBOARD_LOCAL_URL] = normalizeUrl(settings.dashboardLocalUrl)
            prefs[Keys.DASHBOARD_EXTERNAL_URL] = normalizeUrl(settings.dashboardExternalUrl)
        }
    }

    private fun normalizeUrl(raw: String): String = raw.trim().trimEnd('/')

    companion object {
        const val DEFAULT_HA_LOCAL_URL = "http://192.168.3.245"
    }
}
