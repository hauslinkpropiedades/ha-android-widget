package cl.hauslink.hawidget.widget

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
import cl.hauslink.hawidget.data.ClimateLocalSelection
import cl.hauslink.hawidget.data.EntityState
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.MideaDeviceMetadata
import cl.hauslink.hawidget.data.ResolvedClimateUnit
import cl.hauslink.hawidget.data.ServiceCallResult
import cl.hauslink.hawidget.data.SettingsStore
import cl.hauslink.hawidget.data.WidgetStateSnapshot
import cl.hauslink.hawidget.data.WidgetStateStore
import cl.hauslink.hawidget.realtime.HaRealtimeService
import cl.hauslink.hawidget.realtime.ScreenStateReceiver
import cl.hauslink.hawidget.worker.HaSyncWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

object HaWidgetActionKeys {
    val ENTITY_ID = ActionParameters.Key<String>("entity_id")
    val CLIMATE_ZONE = ActionParameters.Key<String>("climate_zone")
    val CLIMATE_POWER_ACTION = ActionParameters.Key<String>("climate_power_action")
    val TEMP_DIRECTION = ActionParameters.Key<Int>("temp_direction")
    val HVAC_MODE = ActionParameters.Key<String>("hvac_mode")
    val FAN_MODE = ActionParameters.Key<String>("fan_mode")

    const val POWER_ACTION_ON = "on"
    const val POWER_ACTION_OFF = "off"
}

private const val GATE_LOG_TAG = "HaGateAction"
private const val GATE_REFRESH_DEBOUNCE_MS = 500L
private const val GATE_REFRESH_MIN_INTERVAL_MS = 1000L
private const val MIDEA_ON_LOG_TAG = "HaMideaPowerOn"
private const val MIDEA_STAGGER_DELAY_MS = 150L
private const val MIDEA_AFTER_HVAC_DELAY_MS = 450L
private const val MIDEA_AFTER_TEMP_DELAY_MS = 900L
private const val MIDEA_AFTER_FAN_DELAY_MS = 450L
private const val MIDEA_AFTER_INDIRECT_WIND_DELAY_MS = 350L
private const val MIDEA_VERIFY_DELAY_MS = 1500L
private const val MIDEA_BROADCAST_AWAIT_MS = 7500L

private val VALID_MIDEA_HVAC_MODES = setOf("cool", "heat", "auto")

internal data class EffectiveClimateSelection(
    val hvacMode: String?,
    val targetTemp: Double?,
    val indirectWind: Boolean?,
    val fanMode: String?,
    val fanIsOnePercent: Boolean,
    val isPowerOn: Boolean,
)

internal fun isMideaIndirectWindOn(
    climateEntityId: String,
    entities: Map<String, EntityState>,
): Boolean {
    val attr = entities[climateEntityId]?.attributes?.get("indirect_wind")?.trim()?.lowercase()
    if (attr == "true" || attr == "on") return true
    if (attr == "false" || attr == "off") return false
    return HaEntitiesConfig.resolveMideaAuxSwitches(climateEntityId, entities)
        .indirectWindSwitches
        .any { it.state.trim().equals("on", ignoreCase = true) }
}

private fun hasKnownIndirectWindState(
    climateEntityId: String,
    entities: Map<String, EntityState>,
): Boolean {
    val attr = entities[climateEntityId]?.attributes?.get("indirect_wind")?.trim()?.lowercase()
    if (attr == "true" || attr == "on" || attr == "false" || attr == "off") return true
    return HaEntitiesConfig.resolveMideaAuxSwitches(climateEntityId, entities)
        .indirectWindSwitches
        .any { sw ->
            val st = sw.state.trim().lowercase()
            st == "on" || st == "off"
        }
}

private fun pickMajorityValue(values: List<String>, tieOrder: List<String> = emptyList()): String? {
    if (values.isEmpty()) return null
    val counts = linkedMapOf<String, Int>()
    values.forEach { v -> counts[v] = (counts[v] ?: 0) + 1 }
    var best: String? = null
    var bestCount = -1
    counts.forEach { (value, count) ->
        if (count > bestCount) {
            best = value
            bestCount = count
        } else if (count == bestCount && best != null) {
            val valRank = tieOrder.indexOf(value)
            val bestRank = tieOrder.indexOf(best)
            if (valRank != -1 && (bestRank == -1 || valRank < bestRank)) {
                best = value
            }
        }
    }
    return best
}

private fun snapAndClampTemp(temp: Double, step: Double, minTemp: Double, maxTemp: Double): Double {
    val safeMin = if (minTemp <= maxTemp) minTemp else 16.0
    val safeMax = if (minTemp <= maxTemp) maxTemp else 30.0
    val safeStep = if (step > 0.0) step else 0.5
    return ((temp / safeStep).roundToInt() * safeStep).coerceIn(safeMin, safeMax)
}

internal fun resolveEffectiveClimateSelection(
    targets: List<ResolvedClimateUnit>,
    entities: Map<String, EntityState>,
    localSelection: ClimateLocalSelection,
): EffectiveClimateSelection {
    val onlineUnits = targets.filter { it.exists }
    val onUnits = onlineUnits.filter { it.isOn }
    val isPowerOn = onUnits.isNotEmpty()
    val pool = onUnits.ifEmpty { onlineUnits }.ifEmpty { targets }

    val minTemp = pool.maxOfOrNull { it.minTemp } ?: 16.0
    val maxTemp = pool.minOfOrNull { it.maxTemp } ?: 30.0
    val step = pool.firstOrNull()?.step ?: 0.5

    val rawHaTemp = pool.mapNotNull { it.targetTemp }.takeIf { it.isNotEmpty() }?.average()
    val targetTemp = if (isPowerOn) {
        rawHaTemp?.let { snapAndClampTemp(it, step, minTemp, maxTemp) }
    } else {
        (localSelection.targetTemp ?: rawHaTemp)?.let { snapAndClampTemp(it, step, minTemp, maxTemp) }
    }

    val hvacMode = if (isPowerOn) {
        val modes = onUnits.map { it.mode.lowercase() }
        if (modes.all { it == modes.first() }) {
            modes.first()
        } else {
            pickMajorityValue(modes, listOf("cool", "heat", "auto")) ?: modes.first()
        }
    } else {
        val saved = localSelection.hvacMode?.trim()?.lowercase()
        saved?.takeIf { it in VALID_MIDEA_HVAC_MODES }
            ?: pool.map { it.mode.lowercase() }.firstOrNull { it in VALID_MIDEA_HVAC_MODES }
    }

    val haIndirectKnown = pool.any { hasKnownIndirectWindState(it.entityId, entities) }
    val haIndirectOn = if (isPowerOn) {
        onUnits.any { isMideaIndirectWindOn(it.entityId, entities) }
    } else {
        pool.any { isMideaIndirectWindOn(it.entityId, entities) }
    }
    val indirectWind = if (isPowerOn) {
        if (haIndirectKnown) haIndirectOn else localSelection.indirectWind
    } else {
        localSelection.indirectWind ?: if (haIndirectKnown) haIndirectOn else null
    }

    val haFanIsOnePercent = pool.any { unit ->
        val numId = HaEntitiesConfig.resolveMideaFanSpeedNumberId(unit.entityId, entities)
        val numVal = numId?.let { entities[it]?.state?.trim()?.toDoubleOrNull() }
        numVal != null && abs(numVal - 1.0) <= 0.05
    }
    val rawHaFanModes = pool.mapNotNull { unit ->
        entities[unit.entityId]?.attributes?.get("fan_mode")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    }
    val haFanMode = pickMajorityValue(rawHaFanModes)

    val savedFan = localSelection.fanMode?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val fanMode: String?
    val fanIsOnePercent: Boolean
    if (isPowerOn) {
        fanMode = if (haFanIsOnePercent) "low" else (haFanMode ?: savedFan)
        fanIsOnePercent = haFanIsOnePercent
    } else {
        fanMode = savedFan ?: if (haFanIsOnePercent) "low" else haFanMode
        fanIsOnePercent = if (savedFan != null) savedFan == "low" else haFanIsOnePercent
    }

    return EffectiveClimateSelection(
        hvacMode = hvacMode,
        targetTemp = targetTemp,
        indirectWind = indirectWind,
        fanMode = fanMode,
        fanIsOnePercent = fanIsOnePercent,
        isPowerOn = isPowerOn,
    )
}

private data class MideaPowerOnProfile(
    val hvacMode: String,
    val targetTemp: Double?,
    val indirectWind: Boolean?,
    val fanMode: String?,
)

private object MideaPowerOnCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var activeJob: Job? = null

    fun launchExclusive(block: suspend CoroutineScope.() -> Unit): Job {
        synchronized(lock) {
            activeJob?.cancel()
            val job = scope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(
                        MIDEA_ON_LOG_TAG,
                        "Error inesperado en secuencia ON: ${e.javaClass.simpleName}: ${e.message}",
                        e,
                    )
                }
            }
            activeJob = job
            return job
        }
    }

    fun cancelActive() {
        synchronized(lock) {
            activeJob?.cancel()
            activeJob = null
        }
    }
}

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

private fun resolveEffectiveClimateZone(
    snapshot: WidgetStateSnapshot,
    explicitZone: String? = null,
): String {
    val explicit = explicitZone?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) return explicit
    val saved = snapshot.selectedClimateZone.trim().takeIf { it.isNotEmpty() }
    return saved ?: HaEntitiesConfig.CLIMATE_ZONE_ALL
}

private fun isAllClimateZone(zone: String): Boolean =
    zone.trim().isEmpty() || zone.trim().equals(HaEntitiesConfig.CLIMATE_ZONE_ALL, ignoreCase = true)

private fun resolveTargetClimateUnits(
    snapshot: WidgetStateSnapshot,
    explicitZone: String? = null,
): List<ResolvedClimateUnit> {
    val zone = resolveEffectiveClimateZone(snapshot, explicitZone)
    return resolveTargetClimateUnits(
        entities = snapshot.entities,
        zone = zone,
        includeAllSlotsWhenAll = false,
    )
}

private fun resolveTargetClimateUnits(
    entities: Map<String, EntityState>,
    zone: String,
    includeAllSlotsWhenAll: Boolean,
): List<ResolvedClimateUnit> {
    val units = HaEntitiesConfig.resolveMideaUnits(entities)
    val onlineUnits = units.filter { it.exists }
    if (isAllClimateZone(zone)) {
        return if (includeAllSlotsWhenAll) units else onlineUnits.ifEmpty { units }
    }
    val selected = onlineUnits.firstOrNull { it.entityId == zone }
        ?: units.firstOrNull { it.entityId == zone }
    return if (selected != null) {
        listOf(selected)
    } else {
        if (includeAllSlotsWhenAll) units else onlineUnits.ifEmpty { units }
    }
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

private object GateActionCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshLock = Any()
    private var pendingRefreshJob: Job? = null
    private var lastRefreshStartedAtMs: Long = 0L

    fun dispatch(block: suspend CoroutineScope.() -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(
                    GATE_LOG_TAG,
                    "Unexpected error dispatching gate pulse | ts=${Instant.now()} | error=${e.javaClass.simpleName}: ${e.message}",
                    e,
                )
            }
        }
    }

    fun cancelPendingRefresh() {
        synchronized(refreshLock) {
            pendingRefreshJob?.cancel()
            pendingRefreshJob = null
        }
    }

    fun scheduleAsyncRefresh(appContext: Context) {
        synchronized(refreshLock) {
            pendingRefreshJob?.cancel()
            pendingRefreshJob = scope.launch {
                val waitMs = synchronized(refreshLock) {
                    val elapsedSinceLast = SystemClock.elapsedRealtime() - lastRefreshStartedAtMs
                    val throttleWait = if (lastRefreshStartedAtMs == 0L) {
                        0L
                    } else {
                        (GATE_REFRESH_MIN_INTERVAL_MS - elapsedSinceLast).coerceAtLeast(0L)
                    }
                    maxOf(GATE_REFRESH_DEBOUNCE_MS, throttleWait)
                }
                delay(waitMs)
                synchronized(refreshLock) {
                    lastRefreshStartedAtMs = SystemClock.elapsedRealtime()
                }
                try {
                    HaSyncWorker.syncNow(appContext)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(
                        GATE_LOG_TAG,
                        "Async widget refresh after gate pulse failed | ts=${Instant.now()} | error=${e.javaClass.simpleName}: ${e.message}",
                    )
                }
            }
        }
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
        val tapTimestamp = Instant.now().toString()
        val tapStartMs = SystemClock.elapsedRealtime()

        GateActionCoordinator.cancelPendingRefresh()

        GateActionCoordinator.dispatch {
            val cachedSensorState = runCatching {
                WidgetStateStore(appContext)
                    .getSnapshot()
                    .entities[HaEntitiesConfig.GATE_SENSOR]
                    ?.state
                    ?.trim()
                    ?.lowercase()
            }.getOrNull()
            val service = HaEntitiesConfig.resolveGateActionService(cachedSensorState)
            val payload = entityPayload(entityId)
            val client = HaApiClient(SettingsStore(appContext))

            val result = client.callServiceWithShortTimeout(
                domain = domain,
                service = service,
                payloadJson = payload,
            )

            val responseTimestamp = Instant.now().toString()
            val elapsedMs = (SystemClock.elapsedRealtime() - tapStartMs).coerceAtLeast(0L)

            result.fold(
                onSuccess = { response ->
                    val fallbackInfo = response.localFallbackReason?.let { " | fallbackDesdeLan=$it" }.orEmpty()
                    Log.i(
                        GATE_LOG_TAG,
                        "Pulso enviado OK | ts=$responseTimestamp | tapTs=$tapTimestamp | elapsedMs=$elapsedMs | canal=${response.channel} | endpoint=${response.endpointUrl} | sensor=${cachedSensorState ?: "unknown"} | servicio=$domain/$service | entity_id=$entityId | http=${response.statusCode}$fallbackInfo",
                    )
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
                        "Error al accionar portón | ts=$responseTimestamp | tapTs=$tapTimestamp | elapsedMs=$elapsedMs | endpoint=$endpoint | sensor=${cachedSensorState ?: "unknown"} | servicio=$domain/$service | entity_id=$entityId$httpInfo$fallbackInfo | error=${error.javaClass.simpleName}: ${error.message}",
                        error,
                    )
                },
            )

            GateActionCoordinator.scheduleAsyncRefresh(appContext)
        }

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
        val client = HaApiClient(appContext)
        val effectiveZone = resolveEffectiveClimateZone(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        val isAllMode = isAllClimateZone(effectiveZone)
        val explicitAction = parameters[HaWidgetActionKeys.CLIMATE_POWER_ACTION]?.trim()?.lowercase()

        var workingEntities = snapshot.entities
        val cachedUnits = HaEntitiesConfig.resolveMideaUnits(workingEntities)
        if (cachedUnits.count { it.exists } < HaEntitiesConfig.CLIMATE_SLOTS.size) {
            client.getStates().onSuccess { freshStates ->
                workingEntities = workingEntities + freshStates.associateBy { it.entityId }
            }
        }

        val stateTargets = resolveTargetClimateUnits(
            entities = workingEntities,
            zone = effectiveZone,
            includeAllSlotsWhenAll = false,
        )
        val shouldTurnOff = when (explicitAction) {
            HaWidgetActionKeys.POWER_ACTION_ON -> false
            HaWidgetActionKeys.POWER_ACTION_OFF -> true
            else -> stateTargets.any { it.isOn }
        }

        val currentSelection = snapshot.climateSelectionFor(effectiveZone)
        val effective = resolveEffectiveClimateSelection(
            targets = stateTargets.ifEmpty {
                resolveTargetClimateUnits(
                    entities = workingEntities,
                    zone = effectiveZone,
                    includeAllSlotsWhenAll = isAllMode,
                )
            },
            entities = workingEntities,
            localSelection = currentSelection,
        )

        Log.i(
            MIDEA_ON_LOG_TAG,
            "ClimateToggleAction | zone=$effectiveZone | isAll=$isAllMode | explicitAction=${explicitAction ?: "toggle"} | accion=${if (shouldTurnOff) "APAGAR" else "ENCENDER_SELECCION"}",
        )

        if (shouldTurnOff) {
            MideaPowerOnCoordinator.cancelActive()
            store.updateClimateSelection(effectiveZone) { prev ->
                ClimateLocalSelection(
                    hvacMode = effective.hvacMode ?: prev.hvacMode,
                    targetTemp = effective.targetTemp ?: prev.targetTemp,
                    indirectWind = effective.indirectWind ?: prev.indirectWind,
                    fanMode = effective.fanMode ?: prev.fanMode,
                )
            }
            val turnOffTargets = stateTargets.ifEmpty {
                resolveTargetClimateUnits(
                    entities = workingEntities,
                    zone = effectiveZone,
                    includeAllSlotsWhenAll = isAllMode,
                )
            }
            if (turnOffTargets.isEmpty()) return
            val anySuccess = executeClimateServiceOnTargets(
                client = client,
                targets = turnOffTargets,
                service = "turn_off",
                payload = emptyMap(),
                syncedStates = workingEntities,
            )
            if (anySuccess) {
                delay(400L)
            }
            HaSyncWorker.syncNow(appContext)
            ensureRealtimeRunning(appContext)
            return
        }

        val turnOnTargets = resolveTargetClimateUnits(
            entities = workingEntities,
            zone = effectiveZone,
            includeAllSlotsWhenAll = isAllMode,
        )
        if (turnOnTargets.isEmpty()) return

        val profile = MideaPowerOnProfile(
            hvacMode = effective.hvacMode?.takeIf { it in VALID_MIDEA_HVAC_MODES } ?: "cool",
            targetTemp = effective.targetTemp,
            indirectWind = effective.indirectWind,
            fanMode = effective.fanMode,
        )
        store.updateClimateSelection(effectiveZone) { prev ->
            prev.copy(
                hvacMode = profile.hvacMode,
                targetTemp = profile.targetTemp ?: prev.targetTemp,
                indirectWind = profile.indirectWind ?: prev.indirectWind,
                fanMode = profile.fanMode ?: prev.fanMode,
            )
        }

        ensureRealtimeRunning(appContext)
        val job = MideaPowerOnCoordinator.launchExclusive {
            val needsPostDelay = turnOnTargetsWithProfile(
                client = client,
                targets = turnOnTargets,
                cachedStates = workingEntities,
                isAllMode = isAllMode,
                profile = profile,
            )
            if (needsPostDelay) {
                delay(400L)
            }
            HaSyncWorker.syncNow(appContext)
        }
        withTimeoutOrNull(MIDEA_BROADCAST_AWAIT_MS) {
            job.join()
        }
    }
}

private data class MideaUnitVerification(
    val unit: ResolvedClimateUnit,
    val metadata: MideaDeviceMetadata,
    val climateState: EntityState?,
    val retryFan: Boolean,
    val retryIndirectWind: Boolean,
) {
    val needsRetry: Boolean
        get() = retryFan || retryIndirectWind
}

private suspend fun turnOnTargetsWithProfile(
    client: HaApiClient,
    targets: List<ResolvedClimateUnit>,
    cachedStates: Map<String, EntityState>,
    isAllMode: Boolean,
    profile: MideaPowerOnProfile,
): Boolean {
    val initialStates = client.getStates().fold(
        onSuccess = { allStates ->
            Log.i(
                MIDEA_ON_LOG_TAG,
                "Pre-carga GET /api/states -> http=200 entidades=${allStates.size} canal=${client.lastChannel ?: "?"}",
            )
            cachedStates + allStates.associateBy { it.entityId }
        },
        onFailure = { err ->
            if (err is CancellationException) throw err
            val httpCode = (err as? HaApiClient.HttpStatusException)?.statusCode?.toString() ?: "N/A"
            Log.w(
                MIDEA_ON_LOG_TAG,
                "Pre-carga GET /api/states fallo -> http=$httpCode error=${err.message}; usando cache",
            )
            cachedStates
        },
    )

    val metadataByEntity = client.resolveMideaDeviceMetadata(
        climateEntityIds = targets.map { it.entityId },
        cachedStates = initialStates,
    )

    Log.i(
        MIDEA_ON_LOG_TAG,
        "Iniciando encendido con seleccion | modo=${if (isAllMode) "Todos" else "Individual"} | hvac=${profile.hvacMode} | temp=${profile.targetTemp ?: "n/a"} | indirect_wind=${profile.indirectWind ?: "n/a"} | fan=${profile.fanMode ?: "n/a"} | objetivos=${targets.size} (${targets.joinToString { "${it.label}:${it.entityId}" }})",
    )

    coroutineScope {
        targets.mapIndexed { index, target ->
            async {
                if (index > 0) {
                    delay(index * MIDEA_STAGGER_DELAY_MS)
                }
                val metadata = metadataByEntity[target.entityId]
                    ?: HaEntitiesConfig.buildFallbackMideaDeviceMetadata(target.entityId, initialStates)
                applyProfileToUnit(
                    client = client,
                    climateEntityId = target.entityId,
                    metadata = metadata,
                    initialStates = initialStates,
                    profile = profile,
                )
            }
        }.awaitAll()
    }

    if (profile.fanMode == null && profile.indirectWind == null) {
        return false
    }

    delay(MIDEA_VERIFY_DELAY_MS)
    val verifyStates = client.getStates().fold(
        onSuccess = { allStates ->
            Log.i(
                MIDEA_ON_LOG_TAG,
                "[verify] GET /api/states -> http=200 entidades=${allStates.size} canal=${client.lastChannel ?: "?"}",
            )
            allStates.associateBy { it.entityId }
        },
        onFailure = { err ->
            if (err is CancellationException) throw err
            val httpCode = (err as? HaApiClient.HttpStatusException)?.statusCode?.toString() ?: "N/A"
            Log.w(
                MIDEA_ON_LOG_TAG,
                "[verify] GET /api/states fallo -> http=$httpCode error=${err.message}; omitiendo reintento",
            )
            return false
        },
    )

    val evaluations = targets.map { target ->
        val metadata = metadataByEntity[target.entityId]
            ?: HaEntitiesConfig.buildFallbackMideaDeviceMetadata(target.entityId, verifyStates)
        val climateState = verifyStates[target.entityId]
        val fanModeActual = climateState?.attributes?.get("fan_mode")?.trim()
        val fanNumId = metadata.fanSpeedNumberId
        val fanNumRaw = fanNumId?.let { verifyStates[it]?.state?.trim() }
        val fanNumParsed = fanNumRaw?.toDoubleOrNull()

        val desiredFan = profile.fanMode?.trim()?.lowercase()
        val retryFan = when {
            desiredFan == null -> false
            desiredFan == "low" -> {
                val fanModeIsAuto = fanModeActual?.equals("auto", ignoreCase = true) == true
                val fanNumberNotOne = fanNumId != null &&
                    fanNumRaw != null &&
                    !fanNumRaw.equals("unavailable", ignoreCase = true) &&
                    !fanNumRaw.equals("unknown", ignoreCase = true) &&
                    (fanNumParsed == null || abs(fanNumParsed - 1.0) > 0.01)
                fanModeIsAuto || fanNumberNotOne
            }
            else -> fanModeActual != null && !fanModeActual.equals(desiredFan, ignoreCase = true)
        }

        val desiredIndirect = profile.indirectWind
        val indirectSwitchStates = metadata.indirectWindSwitchIds.associateWith { id ->
            verifyStates[id]?.state?.trim() ?: "missing"
        }
        val climateIndirectAttr = climateState?.attributes?.get("indirect_wind")?.trim()?.lowercase()
        val retryIndirectWind = when (desiredIndirect) {
            null -> false
            true -> {
                val swOff = metadata.indirectWindSwitchIds.any { id ->
                    verifyStates[id]?.state?.trim()?.equals("off", ignoreCase = true) == true
                }
                val attrOff = climateIndirectAttr == "false" || climateIndirectAttr == "off"
                swOff || attrOff
            }
            false -> {
                val swOn = metadata.indirectWindSwitchIds.any { id ->
                    verifyStates[id]?.state?.trim()?.equals("on", ignoreCase = true) == true
                }
                val attrOn = climateIndirectAttr == "true" || climateIndirectAttr == "on"
                swOn || attrOn
            }
        }

        val evaluation = MideaUnitVerification(
            unit = target,
            metadata = metadata,
            climateState = climateState,
            retryFan = retryFan,
            retryIndirectWind = retryIndirectWind,
        )

        Log.i(
            MIDEA_ON_LOG_TAG,
            "[${target.entityId}][verify] midea_device_id=${metadata.mideaDeviceId ?: "none"} | hvac=${climateState?.state ?: "?"} | temp=${climateState?.attributes?.get("temperature") ?: "?"} | fan_mode=${fanModeActual ?: "?"} | fan_num=${fanNumRaw ?: "n/a"} | indirect_switches=$indirectSwitchStates | reintento=${evaluation.needsRetry} (retryFan=$retryFan, retryIndirect=$retryIndirectWind)",
        )
        evaluation
    }

    val retryList = evaluations.filter { it.needsRetry }
    if (retryList.isEmpty()) {
        Log.i(
            MIDEA_ON_LOG_TAG,
            "[verify] Todos los equipos (${targets.size}/${targets.size}) verificados OK; sin reintento.",
        )
        return false
    }

    Log.w(
        MIDEA_ON_LOG_TAG,
        "[retry] Ejecutando reintento unico para ${retryList.size}/${targets.size} equipo(s): ${retryList.joinToString { it.unit.entityId }}",
    )

    coroutineScope {
        retryList.mapIndexed { index, item ->
            async {
                if (index > 0) {
                    delay(index * MIDEA_STAGGER_DELAY_MS)
                }
                if (item.retryFan && profile.fanMode != null) {
                    val climateStateForFallback = item.climateState ?: initialStates[item.unit.entityId]
                    applyMideaFanSelection(
                        client = client,
                        climateEntityId = item.unit.entityId,
                        metadata = item.metadata,
                        climateState = climateStateForFallback,
                        fanMode = profile.fanMode,
                        phase = "retry-c",
                    )
                    delay(MIDEA_AFTER_FAN_DELAY_MS)
                }
                if (item.retryIndirectWind && profile.indirectWind != null) {
                    applyMideaIndirectWind(
                        client = client,
                        climateEntityId = item.unit.entityId,
                        metadata = item.metadata,
                        desiredOn = profile.indirectWind,
                        phase = "retry-d",
                    )
                    delay(MIDEA_AFTER_INDIRECT_WIND_DELAY_MS)
                }
            }
        }.awaitAll()
    }

    Log.i(
        MIDEA_ON_LOG_TAG,
        "[retry] Reintento unico finalizado para ${retryList.size} equipo(s).",
    )
    return true
}

private suspend fun dispatchMideaStep(
    climateEntityId: String,
    step: String,
    domain: String,
    service: String,
    targetDesc: String,
    block: suspend () -> Result<ServiceCallResult>,
): Boolean {
    return try {
        block().fold(
            onSuccess = { res ->
                Log.i(
                    MIDEA_ON_LOG_TAG,
                    "[$climateEntityId][$step] $domain/$service ($targetDesc) -> http=${res.statusCode} canal=${res.channel}",
                )
                res.statusCode in 200..299
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                val httpCode = (err as? HaApiClient.HttpStatusException)?.statusCode?.toString() ?: "N/A"
                Log.w(
                    MIDEA_ON_LOG_TAG,
                    "[$climateEntityId][$step] $domain/$service ($targetDesc) -> http=$httpCode error=${err.message}",
                )
                false
            },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(
            MIDEA_ON_LOG_TAG,
            "[$climateEntityId][$step] $domain/$service ($targetDesc) -> error=${e.javaClass.simpleName}: ${e.message}",
        )
        false
    }
}

private suspend fun applyMideaFanSelection(
    client: HaApiClient,
    climateEntityId: String,
    metadata: MideaDeviceMetadata,
    climateState: EntityState?,
    fanMode: String,
    phase: String,
): Boolean {
    val normalized = fanMode.trim().lowercase()
    if (normalized != "low") {
        return dispatchMideaStep(
            climateEntityId = climateEntityId,
            step = "$phase-fan-mode",
            domain = "climate",
            service = "set_fan_mode",
            targetDesc = "entity=$climateEntityId, fan_mode=$normalized",
        ) {
            client.callServiceWithResult(
                domain = "climate",
                service = "set_fan_mode",
                entityId = climateEntityId,
                payload = mapOf("fan_mode" to normalized),
            )
        }
    }

    var fanAttrSucceeded = false
    var fanNumberSucceeded = false

    val mideaDeviceId = metadata.mideaDeviceId
    if (mideaDeviceId != null) {
        fanAttrSucceeded = dispatchMideaStep(
            climateEntityId = climateEntityId,
            step = "$phase-fan-attr",
            domain = "midea_ac_lan",
            service = "set_attribute",
            targetDesc = "device_id=$mideaDeviceId, fan_speed=1",
        ) {
            client.callMideaSetAttributeWithResult(
                mideaDeviceId = mideaDeviceId,
                attribute = "fan_speed",
                value = 1,
            )
        }
    }

    val fanNumberId = metadata.fanSpeedNumberId
    if (fanNumberId != null) {
        fanNumberSucceeded = dispatchMideaStep(
            climateEntityId = climateEntityId,
            step = "$phase-fan-num",
            domain = "number",
            service = "set_value",
            targetDesc = "entity=$fanNumberId, value=1",
        ) {
            client.callServiceWithResult(
                domain = "number",
                service = "set_value",
                entityId = fanNumberId,
                payload = mapOf("value" to 1),
            )
        }
    }

    if (!fanAttrSucceeded && !fanNumberSucceeded) {
        val fallbackFanMode = HaEntitiesConfig.selectMideaMinimumFanMode(climateState)
        return dispatchMideaStep(
            climateEntityId = climateEntityId,
            step = "$phase-fan-fallback",
            domain = "climate",
            service = "set_fan_mode",
            targetDesc = "entity=$climateEntityId, fan_mode=$fallbackFanMode",
        ) {
            client.callServiceWithResult(
                domain = "climate",
                service = "set_fan_mode",
                entityId = climateEntityId,
                payload = mapOf("fan_mode" to fallbackFanMode),
            )
        }
    }

    return true
}

private suspend fun applyMideaIndirectWind(
    client: HaApiClient,
    climateEntityId: String,
    metadata: MideaDeviceMetadata,
    desiredOn: Boolean,
    phase: String,
): Boolean {
    var anySucceeded = false

    val mideaDeviceId = metadata.mideaDeviceId
    if (mideaDeviceId != null) {
        if (
            dispatchMideaStep(
                climateEntityId = climateEntityId,
                step = "$phase-indirect-attr",
                domain = "midea_ac_lan",
                service = "set_attribute",
                targetDesc = "device_id=$mideaDeviceId, indirect_wind=$desiredOn",
            ) {
                client.callMideaSetAttributeWithResult(
                    mideaDeviceId = mideaDeviceId,
                    attribute = "indirect_wind",
                    value = desiredOn,
                )
            }
        ) {
            anySucceeded = true
        }
    }

    val swService = if (desiredOn) "turn_on" else "turn_off"
    metadata.indirectWindSwitchIds.forEach { switchId ->
        if (
            dispatchMideaStep(
                climateEntityId = climateEntityId,
                step = "$phase-indirect-sw",
                domain = "switch",
                service = swService,
                targetDesc = "entity=$switchId",
            ) {
                client.callServiceWithResult(
                    domain = "switch",
                    service = swService,
                    entityId = switchId,
                )
            }
        ) {
            anySucceeded = true
        }
    }

    return anySucceeded
}

private suspend fun applyProfileToUnit(
    client: HaApiClient,
    climateEntityId: String,
    metadata: MideaDeviceMetadata,
    initialStates: Map<String, EntityState>,
    profile: MideaPowerOnProfile,
) {
    val climateState = initialStates[climateEntityId]

    Log.i(
        MIDEA_ON_LOG_TAG,
        "[$climateEntityId] Secuencia ON | midea_device_id=${metadata.mideaDeviceId ?: "none"} | hvac=${profile.hvacMode} | temp=${profile.targetTemp ?: "n/a"} | fan=${profile.fanMode ?: "n/a"} | indirect_wind=${profile.indirectWind ?: "n/a"}",
    )

    // a) Encender con el hvac_mode solicitado -> esperar 450 ms
    dispatchMideaStep(
        climateEntityId = climateEntityId,
        step = "a-hvac",
        domain = "climate",
        service = "set_hvac_mode",
        targetDesc = "entity=$climateEntityId, hvac_mode=${profile.hvacMode}",
    ) {
        client.callMideaClimateSilentlyWithResult(
            climateEntityId = climateEntityId,
            service = "set_hvac_mode",
            payload = mapOf("hvac_mode" to profile.hvacMode),
            syncedStates = initialStates,
        )
    }
    delay(MIDEA_AFTER_HVAC_DELAY_MS)

    // b) Fijar temperatura seleccionada en el widget (si está definida)
    if (profile.targetTemp != null) {
        dispatchMideaStep(
            climateEntityId = climateEntityId,
            step = "b-temp",
            domain = "climate",
            service = "set_temperature",
            targetDesc = "entity=$climateEntityId, temp=${profile.targetTemp}, hvac_mode=${profile.hvacMode}",
        ) {
            client.callServiceWithResult(
                domain = "climate",
                service = "set_temperature",
                entityId = climateEntityId,
                payload = mapOf(
                    "temperature" to profile.targetTemp,
                    "hvac_mode" to profile.hvacMode,
                ),
            )
        }
        delay(MIDEA_AFTER_TEMP_DELAY_MS)
    }

    // c) Fijar ventilador seleccionado (si está definido)
    if (profile.fanMode != null) {
        applyMideaFanSelection(
            client = client,
            climateEntityId = climateEntityId,
            metadata = metadata,
            climateState = climateState,
            fanMode = profile.fanMode,
            phase = "c",
        )
        delay(MIDEA_AFTER_FAN_DELAY_MS)
    }

    // d) Fijar "Evitar viento directo" (indirect_wind) según booleano seleccionado
    if (profile.indirectWind != null) {
        applyMideaIndirectWind(
            client = client,
            climateEntityId = climateEntityId,
            metadata = metadata,
            desiredOn = profile.indirectWind,
            phase = "d",
        )
        delay(MIDEA_AFTER_INDIRECT_WIND_DELAY_MS)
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
        val effectiveZone = resolveEffectiveClimateZone(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        val targets = resolveTargetClimateUnits(snapshot, effectiveZone)
        if (targets.isEmpty()) return

        val onTargets = targets.filter { it.isOn }
        val pool = onTargets.ifEmpty { targets }
        val localSelection = snapshot.climateSelectionFor(effectiveZone)
        val effective = resolveEffectiveClimateSelection(targets, snapshot.entities, localSelection)
        val currentTarget = effective.targetTemp
            ?: pool.mapNotNull { it.currentTemp }.average().takeIf { !it.isNaN() }
            ?: 22.0

        val minTemp = targets.maxOfOrNull { it.minTemp } ?: 16.0
        val maxTemp = targets.minOfOrNull { it.maxTemp } ?: 30.0
        val safeMin = if (minTemp <= maxTemp) minTemp else 16.0
        val safeMax = if (minTemp <= maxTemp) maxTemp else 30.0
        val step = targets.firstOrNull()?.step ?: 0.5

        val snappedCurrent = (currentTarget / step).roundToInt() * step
        val nextTemp = snapAndClampTemp(snappedCurrent + direction * step, step, safeMin, safeMax)

        store.updateClimateSelection(effectiveZone) { it.copy(targetTemp = nextTemp) }
        HaDashboardWidget().updateAll(appContext)

        if (onTargets.isEmpty()) {
            return
        }

        val client = HaApiClient(SettingsStore(appContext))
        val anySuccess = executeClimateServiceOnTargets(
            client = client,
            targets = onTargets,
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
        val mode = parameters[HaWidgetActionKeys.HVAC_MODE]?.trim()?.lowercase() ?: return
        val store = WidgetStateStore(appContext)
        val snapshot = store.getSnapshot()
        val effectiveZone = resolveEffectiveClimateZone(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        val isAllMode = isAllClimateZone(effectiveZone)
        val client = HaApiClient(appContext)

        var workingEntities = snapshot.entities
        val cachedUnits = HaEntitiesConfig.resolveMideaUnits(workingEntities)
        if (cachedUnits.count { it.exists } < HaEntitiesConfig.CLIMATE_SLOTS.size) {
            client.getStates().onSuccess { freshStates ->
                workingEntities = workingEntities + freshStates.associateBy { it.entityId }
            }
        }

        val turnOnTargets = resolveTargetClimateUnits(
            entities = workingEntities,
            zone = effectiveZone,
            includeAllSlotsWhenAll = isAllMode,
        )
        if (turnOnTargets.isEmpty()) return

        val effective = resolveEffectiveClimateSelection(
            targets = turnOnTargets,
            entities = workingEntities,
            localSelection = snapshot.climateSelectionFor(effectiveZone),
        )
        val profile = MideaPowerOnProfile(
            hvacMode = mode,
            targetTemp = effective.targetTemp,
            indirectWind = effective.indirectWind,
            fanMode = effective.fanMode,
        )

        store.updateClimateSelection(effectiveZone) { prev ->
            prev.copy(
                hvacMode = mode,
                targetTemp = profile.targetTemp ?: prev.targetTemp,
                indirectWind = profile.indirectWind ?: prev.indirectWind,
                fanMode = profile.fanMode ?: prev.fanMode,
            )
        }

        ensureRealtimeRunning(appContext)
        val job = MideaPowerOnCoordinator.launchExclusive {
            val needsPostDelay = turnOnTargetsWithProfile(
                client = client,
                targets = turnOnTargets,
                cachedStates = workingEntities,
                isAllMode = isAllMode,
                profile = profile,
            )
            if (needsPostDelay) {
                delay(400L)
            }
            HaSyncWorker.syncNow(appContext)
        }
        withTimeoutOrNull(MIDEA_BROADCAST_AWAIT_MS) {
            job.join()
        }
    }
}

class ClimateToggleIndirectWindAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val store = WidgetStateStore(appContext)
        val snapshot = store.getSnapshot()
        val effectiveZone = resolveEffectiveClimateZone(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        val targets = resolveTargetClimateUnits(snapshot, effectiveZone)
        if (targets.isEmpty()) return

        val onTargets = targets.filter { it.isOn }
        val effective = resolveEffectiveClimateSelection(
            targets = targets,
            entities = snapshot.entities,
            localSelection = snapshot.climateSelectionFor(effectiveZone),
        )
        val currentlyOn = effective.indirectWind ?: false
        val desiredOn = !currentlyOn

        store.updateClimateSelection(effectiveZone) { it.copy(indirectWind = desiredOn) }
        HaDashboardWidget().updateAll(appContext)

        if (onTargets.isEmpty()) {
            return
        }

        val client = HaApiClient(appContext)
        val metadataByEntity = client.resolveMideaDeviceMetadata(
            climateEntityIds = onTargets.map { it.entityId },
            cachedStates = snapshot.entities,
        )

        var anySuccess = false
        coroutineScope {
            onTargets.map { target ->
                async {
                    val metadata = metadataByEntity[target.entityId]
                        ?: HaEntitiesConfig.buildFallbackMideaDeviceMetadata(target.entityId, snapshot.entities)
                    applyMideaIndirectWind(
                        client = client,
                        climateEntityId = target.entityId,
                        metadata = metadata,
                        desiredOn = desiredOn,
                        phase = "toggle",
                    )
                }
            }.awaitAll().forEach { if (it) anySuccess = true }
        }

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
        val fanMode = parameters[HaWidgetActionKeys.FAN_MODE]?.trim()?.lowercase() ?: return
        val store = WidgetStateStore(appContext)
        val snapshot = store.getSnapshot()
        val effectiveZone = resolveEffectiveClimateZone(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        val targets = resolveTargetClimateUnits(snapshot, effectiveZone)
        if (targets.isEmpty()) return

        store.updateClimateSelection(effectiveZone) { it.copy(fanMode = fanMode) }
        HaDashboardWidget().updateAll(appContext)

        val onTargets = targets.filter { it.isOn }
        if (onTargets.isEmpty()) {
            return
        }

        val client = HaApiClient(SettingsStore(appContext))
        val anySuccess = executeClimateServiceOnTargets(
            client = client,
            targets = onTargets,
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

class ToggleTermoAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val entityId = parameters[HaWidgetActionKeys.ENTITY_ID]?.takeIf { it.isNotBlank() }
            ?: HaEntitiesConfig.TERMO_SWITCH
        val domain = entityId.substringBefore('.', "switch")
        val client = HaApiClient(SettingsStore(appContext))
        val result = client.callService(
            domain = domain,
            service = "toggle",
            payloadJson = entityPayload(entityId),
        )
        if (result.isSuccess) {
            delay(350L)
        }
        HaSyncWorker.syncNow(appContext)
        ensureRealtimeRunning(appContext)
    }
}
