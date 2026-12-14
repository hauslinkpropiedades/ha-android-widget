package cl.hauslink.hawidget.widget

import android.content.Context
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
import cl.hauslink.hawidget.data.EntityState
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.ResolvedClimateUnit
import cl.hauslink.hawidget.data.SettingsStore
import cl.hauslink.hawidget.data.WidgetStateSnapshot
import cl.hauslink.hawidget.data.WidgetStateStore
import cl.hauslink.hawidget.realtime.HaRealtimeService
import cl.hauslink.hawidget.realtime.ScreenStateReceiver
import cl.hauslink.hawidget.worker.HaSyncWorker
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

object HaWidgetActionKeys {
    val ENTITY_ID = ActionParameters.Key<String>("entity_id")
    val CLIMATE_ZONE = ActionParameters.Key<String>("climate_zone")
    val TEMP_DIRECTION = ActionParameters.Key<Int>("temp_direction")
    val HVAC_MODE = ActionParameters.Key<String>("hvac_mode")
    val FAN_MODE = ActionParameters.Key<String>("fan_mode")
}

private const val GATE_LOG_TAG = "HaGateAction"
private const val GATE_POST_TRIGGER_DELAY_MS = 1500L

private fun ensureRealtimeRunning(context: Context) {
    val appContext = context.applicationContext
    ScreenStateReceiver.register(appContext)
    HaRealtimeService.startIfUnlocked(appContext, forceSync = false)
}

private fun JsonObjectBuilder.putEntityIds(entityIds: List<String>) {
    if (entityIds.size == 1) {
        put("entity_id", entityIds.first())
    } else {
        put(
            "entity_id",
            buildJsonArray {
                entityIds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
            },
        )
    }
}

private fun entityPayload(entityId: String): String =
    buildJsonObject {
        put("entity_id", entityId)
    }.toString()

private fun resolveTargetClimateUnits(
    snapshot: WidgetStateSnapshot,
    explicitZone: String? = null,
): List<ResolvedClimateUnit> {
    val units = HaEntitiesConfig.resolveMideaUnits(snapshot.entities)
    val onlineUnits = units.filter { it.exists }
    val zone = explicitZone?.takeIf { it.isNotBlank() } ?: snapshot.selectedClimateZone
    if (zone == HaEntitiesConfig.CLIMATE_ZONE_ALL) {
        return onlineUnits
    }
    val selected = onlineUnits.firstOrNull { it.entityId == zone }
    return if (selected != null) listOf(selected) else onlineUnits
}

private suspend fun executeClimateServiceOnTargets(
    client: HaApiClient,
    targets: List<ResolvedClimateUnit>,
    service: String,
    payload: Map<String, Any>,
    syncedStates: Map<String, EntityState>,
): Boolean = coroutineScope {
    targets.map { target ->
        async {
            client.callMideaClimateSilently(
                climateEntityId = target.entityId,
                service = service,
                payload = payload,
                syncedStates = syncedStates,
            )
        }
    }.awaitAll().any { it.isSuccess }
}

class ToggleLightAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val entityId = parameters[HaWidgetActionKeys.ENTITY_ID] ?: return
        val domain = entityId.substringBefore('.', "switch")
        val client = HaApiClient(SettingsStore(context.applicationContext))
        val result = client.callService(
            domain = domain,
            service = "toggle",
            payloadJson = entityPayload(entityId),
        )
        if (result.isSuccess) {
            delay(350L)
        }
        HaSyncWorker.syncNow(context.applicationContext)
        ensureRealtimeRunning(context.applicationContext)
    }
}

class TurnOffAllLightsAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val snapshot = WidgetStateStore(appContext).getSnapshot()
        val onIds = HaEntitiesConfig.LIGHT_ENTITY_IDS
            .filter { id -> snapshot.entities[id]?.state.equals("on", ignoreCase = true) }
        val targetIds = onIds.ifEmpty { HaEntitiesConfig.LIGHT_ENTITY_IDS }

        val client = HaApiClient(SettingsStore(appContext))
        val lightIds = targetIds.filter { it.startsWith("light.") }
        val switchIds = targetIds.filter { !it.startsWith("light.") }

        var anySuccess = false
        if (lightIds.isNotEmpty()) {
            val res = client.callService(
                domain = "light",
                service = "turn_off",
                payloadJson = buildJsonObject { putEntityIds(lightIds) }.toString(),
            )
            if (res.isSuccess) anySuccess = true
        }
        if (switchIds.isNotEmpty()) {
            val res = client.callService(
                domain = "switch",
                service = "turn_off",
                payloadJson = buildJsonObject { putEntityIds(switchIds) }.toString(),
            )
            if (res.isSuccess) anySuccess = true
        }
        if (anySuccess) {
            delay(350L)
        }
        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}

class TriggerGateAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val entityId = parameters[HaWidgetActionKeys.ENTITY_ID]?.takeIf { it.isNotBlank() }
            ?: HaEntitiesConfig.GATE_SWITCH
        val domain = HaEntitiesConfig.GATE_ACTION_DOMAIN
        val service = HaEntitiesConfig.GATE_ACTION_SERVICE
        val payload = entityPayload(entityId)
        val client = HaApiClient(SettingsStore(appContext))

        val result = client.callServiceWithResult(
            domain = domain,
            service = service,
            payloadJson = payload,
        )

        result.fold(
            onSuccess = { response ->
                val fallbackInfo = response.localFallbackReason?.let { " | fallbackDesdeLan=$it" }.orEmpty()
                Log.i(
                    GATE_LOG_TAG,
                    "Pulso enviado OK | canal=${response.channel} | endpoint=${response.endpointUrl} | servicio=$domain/$service | entity_id=$entityId | http=${response.statusCode}$fallbackInfo",
                )
                if (response.statusCode in 200..299) {
                    delay(GATE_POST_TRIGGER_DELAY_MS)
                }
            },
            onFailure = { error ->
                val httpStatus = (error as? HaApiClient.HttpStatusException)?.statusCode
                val endpoint = (error as? HaApiClient.HttpStatusException)?.endpointUrl?.takeIf { it.isNotBlank() }
                    ?: client.lastAttemptedUrl
                    ?: "desconocido"
                val fallbackInfo = client.lastLocalFallbackReason?.let { " | fallbackDesdeLan=$it" }.orEmpty()
                val httpInfo = httpStatus?.let { " | http=$it" } ?: " | http=N/A"
                Log.e(
                    GATE_LOG_TAG,
                    "Error al accionar portón | endpoint=$endpoint | servicio=$domain/$service | entity_id=$entityId$httpInfo$fallbackInfo | error=${error.javaClass.simpleName}: ${error.message}",
                    error,
                )
            },
        )

        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}

class SelectClimateZoneAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val zone = parameters[HaWidgetActionKeys.CLIMATE_ZONE] ?: HaEntitiesConfig.CLIMATE_ZONE_ALL
        WidgetStateStore(appContext).setSelectedClimateZone(zone)
        HaDashboardWidget().updateAll(appContext)
    }
}

class ClimateToggleAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val store = WidgetStateStore(appContext)
        val snapshot = store.getSnapshot()
        val targets = resolveTargetClimateUnits(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        if (targets.isEmpty()) return

        val isActive = targets.any { it.isOn }

        val client = HaApiClient(SettingsStore(appContext))
        val anySuccess = if (isActive) {
            executeClimateServiceOnTargets(
                client = client,
                targets = targets,
                service = "turn_off",
                payload = emptyMap(),
                syncedStates = snapshot.entities,
            )
        } else {
            coroutineScope {
                targets.map { target ->
                    async {
                        val turnOnResult = client.callMideaClimateSilently(
                            climateEntityId = target.entityId,
                            service = "turn_on",
                            payload = emptyMap(),
                            syncedStates = snapshot.entities,
                        )
                        if (turnOnResult.isFailure) {
                            client.callMideaClimateSilently(
                                climateEntityId = target.entityId,
                                service = "set_hvac_mode",
                                payload = mapOf("hvac_mode" to "auto"),
                            )
                        } else {
                            turnOnResult
                        }
                    }
                }.awaitAll().any { it.isSuccess }
            }
        }

        if (anySuccess) {
            delay(400L)
        }
        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}

class ClimateTempDeltaAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val direction = parameters[HaWidgetActionKeys.TEMP_DIRECTION] ?: return
        val store = WidgetStateStore(appContext)
        val snapshot = store.getSnapshot()
        val targets = resolveTargetClimateUnits(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        if (targets.isEmpty()) return

        val onTargets = targets.filter { it.isOn }
        val pool = onTargets.ifEmpty { targets }
        val currentTarget = pool.mapNotNull { it.targetTemp }.average().takeIf { !it.isNaN() }
            ?: pool.mapNotNull { it.currentTemp }.average().takeIf { !it.isNaN() }
            ?: 22.0

        val minTemp = targets.maxOfOrNull { it.minTemp } ?: 16.0
        val maxTemp = targets.minOfOrNull { it.maxTemp } ?: 30.0
        val safeMin = if (minTemp <= maxTemp) minTemp else 16.0
        val safeMax = if (minTemp <= maxTemp) maxTemp else 30.0
        val step = targets.firstOrNull()?.step ?: 0.5

        val snappedCurrent = (currentTarget / step).roundToInt() * step
        val nextTemp = (snappedCurrent + direction * step)
            .let { (it / step).roundToInt() * step }
            .coerceIn(safeMin, safeMax)

        val client = HaApiClient(SettingsStore(appContext))
        val anySuccess = executeClimateServiceOnTargets(
            client = client,
            targets = targets,
            service = "set_temperature",
            payload = mapOf("temperature" to nextTemp),
            syncedStates = snapshot.entities,
        )
        if (anySuccess) {
            delay(400L)
        }
        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}

class ClimateSetModeAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val mode = parameters[HaWidgetActionKeys.HVAC_MODE] ?: return
        val snapshot = WidgetStateStore(appContext).getSnapshot()
        val targets = resolveTargetClimateUnits(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        if (targets.isEmpty()) return

        val client = HaApiClient(SettingsStore(appContext))
        val anySuccess = executeClimateServiceOnTargets(
            client = client,
            targets = targets,
            service = "set_hvac_mode",
            payload = mapOf("hvac_mode" to mode),
            syncedStates = snapshot.entities,
        )
        if (anySuccess) {
            delay(400L)
        }
        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}

class ClimateSetFanAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val fanMode = parameters[HaWidgetActionKeys.FAN_MODE] ?: return
        val snapshot = WidgetStateStore(appContext).getSnapshot()
        val targets = resolveTargetClimateUnits(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        if (targets.isEmpty()) return

        val client = HaApiClient(SettingsStore(appContext))
        val anySuccess = executeClimateServiceOnTargets(
            client = client,
            targets = targets,
            service = "set_fan_mode",
            payload = mapOf("fan_mode" to fanMode),
            syncedStates = snapshot.entities,
        )
        if (anySuccess) {
            delay(400L)
        }
        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}

class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}
