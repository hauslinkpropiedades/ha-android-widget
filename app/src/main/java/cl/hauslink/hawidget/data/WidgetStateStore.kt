package cl.hauslink.hawidget.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

private val Context.widgetStateDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ha_widget_state"
)

data class ClimateLocalSelection(
    val hvacMode: String? = null,
    val targetTemp: Double? = null,
    val indirectWind: Boolean? = null,
    val fanMode: String? = null,
)

data class WidgetStateSnapshot(
    val entities: Map<String, EntityState> = emptyMap(),
    val temperatureSensors: List<ResolvedTemperatureSensor> = HaEntitiesConfig.resolveTemperatureSensors(entities),
    val connectionType: String = "",
    val isConnected: Boolean = false,
    val updatedAtMillis: Long = 0L,
    val errorMessage: String? = null,
    val selectedClimateZone: String = HaEntitiesConfig.CLIMATE_ZONE_ALL,
    val climateSelections: Map<String, ClimateLocalSelection> = emptyMap(),
) {
    fun climateSelectionFor(zone: String): ClimateLocalSelection {
        val key = normalizeClimateZoneKey(zone)
        return climateSelections[key] ?: ClimateLocalSelection()
    }
}

private fun normalizeClimateZoneKey(zone: String): String =
    zone.trim().ifBlank { HaEntitiesConfig.CLIMATE_ZONE_ALL }

class WidgetStateStore(private val context: Context) {

    private object Keys {
        val STATES_JSON = stringPreferencesKey("states_json")
        val CONNECTION_TYPE = stringPreferencesKey("connection_type")
        val IS_CONNECTED = booleanPreferencesKey("is_connected")
        val UPDATED_AT_MILLIS = longPreferencesKey("updated_at_millis")
        val ERROR_MESSAGE = stringPreferencesKey("error_message")
        val SELECTED_CLIMATE_ZONE = stringPreferencesKey("selected_climate_zone")
        val CLIMATE_SELECTIONS_JSON = stringPreferencesKey("climate_selections_json")
    }

    val snapshotFlow: Flow<WidgetStateSnapshot> = context.widgetStateDataStore.data.map { prefs ->
        val decodedEntities = decodeEntities(prefs[Keys.STATES_JSON].orEmpty())
        val decodedSelections = decodeClimateSelections(prefs[Keys.CLIMATE_SELECTIONS_JSON].orEmpty())
        WidgetStateSnapshot(
            entities = decodedEntities,
            temperatureSensors = HaEntitiesConfig.resolveTemperatureSensors(decodedEntities),
            connectionType = prefs[Keys.CONNECTION_TYPE].orEmpty(),
            isConnected = prefs[Keys.IS_CONNECTED] ?: false,
            updatedAtMillis = prefs[Keys.UPDATED_AT_MILLIS] ?: 0L,
            errorMessage = prefs[Keys.ERROR_MESSAGE],
            selectedClimateZone = prefs[Keys.SELECTED_CLIMATE_ZONE]
                ?.takeIf { it.isNotBlank() }
                ?: HaEntitiesConfig.CLIMATE_ZONE_ALL,
            climateSelections = decodedSelections,
        )
    }

    suspend fun getSnapshot(): WidgetStateSnapshot = snapshotFlow.first()

    suspend fun setSelectedClimateZone(zone: String) {
        val normalized = normalizeClimateZoneKey(zone)
        context.widgetStateDataStore.edit { prefs ->
            prefs[Keys.SELECTED_CLIMATE_ZONE] = normalized
        }
    }

    suspend fun updateClimateSelection(
        zone: String,
        transform: (ClimateLocalSelection) -> ClimateLocalSelection,
    ) {
        val key = normalizeClimateZoneKey(zone)
        context.widgetStateDataStore.edit { prefs ->
            val currentMap = decodeClimateSelections(prefs[Keys.CLIMATE_SELECTIONS_JSON].orEmpty()).toMutableMap()
            val updated = transform(currentMap[key] ?: ClimateLocalSelection())
            currentMap[key] = updated
            prefs[Keys.CLIMATE_SELECTIONS_JSON] = encodeClimateSelections(currentMap)
        }
    }

    suspend fun saveSuccess(
        entities: Map<String, EntityState>,
        connectionType: String,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ) {
        val encoded = encodeEntities(entities)
        context.widgetStateDataStore.edit { prefs ->
            prefs[Keys.STATES_JSON] = encoded
            prefs[Keys.CONNECTION_TYPE] = connectionType
            prefs[Keys.IS_CONNECTED] = true
            prefs[Keys.UPDATED_AT_MILLIS] = updatedAtMillis
            prefs.remove(Keys.ERROR_MESSAGE)
        }
    }

    suspend fun mergeSuccess(
        updates: Map<String, EntityState>,
        connectionType: String,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ) {
        if (updates.isEmpty()) return
        context.widgetStateDataStore.edit { prefs ->
            val existing = decodeEntities(prefs[Keys.STATES_JSON].orEmpty())
            val merged = existing + updates
            prefs[Keys.STATES_JSON] = encodeEntities(merged)
            prefs[Keys.CONNECTION_TYPE] = connectionType
            prefs[Keys.IS_CONNECTED] = true
            prefs[Keys.UPDATED_AT_MILLIS] = updatedAtMillis
            prefs.remove(Keys.ERROR_MESSAGE)
        }
    }

    suspend fun saveError(errorMessage: String?) {
        context.widgetStateDataStore.edit { prefs ->
            prefs[Keys.IS_CONNECTED] = false
            if (!errorMessage.isNullOrBlank()) {
                prefs[Keys.ERROR_MESSAGE] = errorMessage
            } else {
                prefs.remove(Keys.ERROR_MESSAGE)
            }
        }
    }

    private fun encodeClimateSelections(selections: Map<String, ClimateLocalSelection>): String {
        val root = buildJsonObject {
            selections.forEach { (zoneKey, sel) ->
                putJsonObject(zoneKey) {
                    sel.hvacMode?.let { put("hvac_mode", it) }
                    sel.targetTemp?.let { put("target_temp", it) }
                    sel.indirectWind?.let { put("indirect_wind", it) }
                    sel.fanMode?.let { put("fan_mode", it) }
                }
            }
        }
        return root.toString()
    }

    private fun decodeClimateSelections(rawJson: String): Map<String, ClimateLocalSelection> {
        if (rawJson.isBlank()) return emptyMap()
        return try {
            val root = Json.parseToJsonElement(rawJson).jsonObject
            buildMap {
                root.forEach { (zoneKey, element) ->
                    val obj = element as? JsonObject ?: return@forEach
                    val hvacMode = obj["hvac_mode"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    val targetTemp = obj["target_temp"]?.jsonPrimitive?.content?.toDoubleOrNull()
                    val indirectWind = obj["indirect_wind"]?.jsonPrimitive?.content?.lowercase()?.let { raw ->
                        when (raw) {
                            "true" -> true
                            "false" -> false
                            else -> null
                        }
                    }
                    val fanMode = obj["fan_mode"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    put(
                        zoneKey,
                        ClimateLocalSelection(
                            hvacMode = hvacMode,
                            targetTemp = targetTemp,
                            indirectWind = indirectWind,
                            fanMode = fanMode,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun encodeEntities(entities: Map<String, EntityState>): String {
        val root = buildJsonObject {
            entities.forEach { (entityId, entity) ->
                putJsonObject(entityId) {
                    put("state", entity.state)
                    putJsonObject("attributes") {
                        entity.attributes.forEach { (attrKey, attrValue) ->
                            put(attrKey, attrValue)
                        }
                    }
                }
            }
        }
        return root.toString()
    }

    private fun decodeEntities(rawJson: String): Map<String, EntityState> {
        if (rawJson.isBlank()) return emptyMap()
        return try {
            val root = Json.parseToJsonElement(rawJson).jsonObject
            buildMap {
                root.forEach { (entityId, element) ->
                    val obj = element as? JsonObject ?: return@forEach
                    val state = obj["state"]?.jsonPrimitive?.content.orEmpty()
                    val attrsObj = obj["attributes"] as? JsonObject
                    val attrs = buildMap {
                        attrsObj?.forEach { (attrKey, attrValue) ->
                            put(attrKey, attrValue.jsonPrimitive.content)
                        }
                    }
                    put(
                        entityId,
                        EntityState(
                            entityId = entityId,
                            state = state,
                            attributes = attrs,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
