package cl.hauslink.hawidget.widget

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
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
private const val MIDEA_DEFAULT_ON_LOG_TAG = "HaMideaDefaultOn"
private const val MIDEA_DEFAULT_COOL_TEMP = 24.0
private const val MIDEA_STAGGER_DELAY_MS = 150L
private const val MIDEA_AFTER_HVAC_DELAY_MS = 450L
private const val MIDEA_AFTER_TEMP_DELAY_MS = 900L
private const val MIDEA_AFTER_FAN_DELAY_MS = 450L
private const val MIDEA_AFTER_INDIRECT_WIND_DELAY_MS = 350L
private const val MIDEA_VERIFY_DELAY_MS = 1500L
private const val MIDEA_BROADCAST_AWAIT_MS = 7500L

private object MideaDefaultOnCoordinator {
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
                        MIDEA_DEFAULT_ON_LOG_TAG,
                        "Error inesperado en secuencia default ON: ${e.javaClass.simpleName}: ${e.message}",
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

        Log.i(
            MIDEA_DEFAULT_ON_LOG_TAG,
            "ClimateToggleAction | zone=$effectiveZone | isAll=$isAllMode | explicitAction=${explicitAction ?: "toggle"} | accion=${if (shouldTurnOff) "APAGAR" else "ENCENDER_DEFAULT_24C"}",
        )

        if (shouldTurnOff) {
            MideaDefaultOnCoordinator.cancelActive()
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

        ensureRealtimeRunning(appContext)
        val job = MideaDefaultOnCoordinator.launchExclusive {
            val needsPostDelay = turnOnTargetsWithDefaultProfile(
                client = client,
                targets = turnOnTargets,
                cachedStates = workingEntities,
                isAllMode = isAllMode,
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

private fun hasCachedDefaultOnMetadata(
    climateEntityId: String,
    states: Map<String, EntityState>,
): Boolean {
    val attrs = states[climateEntityId]?.attributes ?: return false
    return attrs.containsKey("fan_modes") &&
        attrs.containsKey("swing_modes") &&
        attrs.containsKey("preset_modes")
}

private data class MideaUnitVerification(
    val unit: ResolvedClimateUnit,
    val metadata: MideaDeviceMetadata,
    val climateState: EntityState?,
    val fanModeIsAuto: Boolean,
    val fanNumberNotOne: Boolean,
    val indirectWindOff: Boolean,
) {
    val needsRetry: Boolean
        get() = fanModeIsAuto || fanNumberNotOne || indirectWindOff
}

private suspend fun turnOnTargetsWithDefaultProfile(
    client: HaApiClient,
    targets: List<ResolvedClimateUnit>,
    cachedStates: Map<String, EntityState>,
    isAllMode: Boolean,
): Boolean {
    // Always refresh /api/states before turning on so secondary switches (eco/boost/sleep/screen_display)
    // and live climate attributes are current regardless of cached widget states.
    val initialStates = client.getStates().fold(
        onSuccess = { allStates ->
            Log.i(
                MIDEA_DEFAULT_ON_LOG_TAG,
                "Pre-carga GET /api/states -> http=200 entidades=${allStates.size} canal=${client.lastChannel ?: "?"}",
            )
            cachedStates + allStates.associateBy { it.entityId }
        },
        onFailure = { err ->
            if (err is CancellationException) throw err
            val httpCode = (err as? HaApiClient.HttpStatusException)?.statusCode?.toString() ?: "N/A"
            Log.w(
                MIDEA_DEFAULT_ON_LOG_TAG,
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
        MIDEA_DEFAULT_ON_LOG_TAG,
        "Iniciando perfil default ON | modo=${if (isAllMode) "Todos" else "Individual"} | objetivos=${targets.size} (${targets.joinToString { "${it.label}:${it.entityId}" }})",
    )

    coroutineScope {
        targets.mapIndexed { index, target ->
            async {
                if (index > 0) {
                    delay(index * MIDEA_STAGGER_DELAY_MS)
                }
                val metadata = metadataByEntity[target.entityId]
                    ?: HaEntitiesConfig.buildFallbackMideaDeviceMetadata(target.entityId, initialStates)
                applyDefaultOnProfileToUnit(
                    client = client,
                    climateEntityId = target.entityId,
                    metadata = metadata,
                    initialStates = initialStates,
                )
            }
        }.awaitAll()
    }

    // 4) Pasada obligatoria de verificación y reintento único
    delay(MIDEA_VERIFY_DELAY_MS)
    val verifyStates = client.getStates().fold(
        onSuccess = { allStates ->
            Log.i(
                MIDEA_DEFAULT_ON_LOG_TAG,
                "[verify] GET /api/states -> http=200 entidades=${allStates.size} canal=${client.lastChannel ?: "?"}",
            )
            allStates.associateBy { it.entityId }
        },
        onFailure = { err ->
            if (err is CancellationException) throw err
            val httpCode = (err as? HaApiClient.HttpStatusException)?.statusCode?.toString() ?: "N/A"
            Log.w(
                MIDEA_DEFAULT_ON_LOG_TAG,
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
        val fanModeIsAuto = fanModeActual?.equals("auto", ignoreCase = true) == true

        val fanNumId = metadata.fanSpeedNumberId
        val fanNumRaw = fanNumId?.let { verifyStates[it]?.state?.trim() }
        val fanNumParsed = fanNumRaw?.toDoubleOrNull()
        val fanNumberNotOne = fanNumId != null &&
            fanNumRaw != null &&
            !fanNumRaw.equals("unavailable", ignoreCase = true) &&
            !fanNumRaw.equals("unknown", ignoreCase = true) &&
            (fanNumParsed == null || abs(fanNumParsed - 1.0) > 0.01)

        val indirectSwitchStates = metadata.indirectWindSwitchIds.associateWith { id ->
            verifyStates[id]?.state?.trim() ?: "missing"
        }
        val indirectSwitchOff = metadata.indirectWindSwitchIds.any { id ->
            verifyStates[id]?.state?.trim()?.equals("off", ignoreCase = true) == true
        }
        val climateIndirectAttr = climateState?.attributes?.get("indirect_wind")?.trim()?.lowercase()
        val climateIndirectOff = climateIndirectAttr == "false" || climateIndirectAttr == "off"
        val indirectWindOff = indirectSwitchOff || climateIndirectOff

        val evaluation = MideaUnitVerification(
            unit = target,
            metadata = metadata,
            climateState = climateState,
            fanModeIsAuto = fanModeIsAuto,
            fanNumberNotOne = fanNumberNotOne,
            indirectWindOff = indirectWindOff,
        )

        Log.i(
            MIDEA_DEFAULT_ON_LOG_TAG,
            "[${target.entityId}][verify] midea_device_id=${metadata.mideaDeviceId ?: "none"} | hvac=${climateState?.state ?: "?"} | temp=${climateState?.attributes?.get("temperature") ?: "?"} | fan_mode=${fanModeActual ?: "?"} | fan_num=${fanNumRaw ?: "n/a"} | indirect_switches=$indirectSwitchStates | reintento=${evaluation.needsRetry} (fanAuto=$fanModeIsAuto, fanNumNotOne=$fanNumberNotOne, indirectOff=$indirectWindOff)",
        )
        evaluation
    }

    val retryList = evaluations.filter { it.needsRetry }
    if (retryList.isEmpty()) {
        Log.i(
            MIDEA_DEFAULT_ON_LOG_TAG,
            "[verify] Todos los equipos (${targets.size}/${targets.size}) verificados OK; sin reintento.",
        )
        return false
    }

    Log.w(
        MIDEA_DEFAULT_ON_LOG_TAG,
        "[retry] Ejecutando reintento unico (pasos c y d) para ${retryList.size}/${targets.size} equipo(s): ${retryList.joinToString { it.unit.entityId }}",
    )

    coroutineScope {
        retryList.mapIndexed { index, item ->
            async {
                if (index > 0) {
                    delay(index * MIDEA_STAGGER_DELAY_MS)
                }
                val climateStateForFallback = item.climateState ?: initialStates[item.unit.entityId]
                applyMideaFanSpeedOnePercent(
                    client = client,
                    climateEntityId = item.unit.entityId,
                    metadata = item.metadata,
                    climateState = climateStateForFallback,
                    phase = "retry-c",
                )
                delay(MIDEA_AFTER_FAN_DELAY_MS)
                applyMideaIndirectWindOn(
                    client = client,
                    climateEntityId = item.unit.entityId,
                    metadata = item.metadata,
                    phase = "retry-d",
                )
                delay(MIDEA_AFTER_INDIRECT_WIND_DELAY_MS)
            }
        }.awaitAll()
    }

    Log.i(
        MIDEA_DEFAULT_ON_LOG_TAG,
        "[retry] Reintento unico finalizado para ${retryList.size} equipo(s).",
    )
    return true
}

private suspend fun dispatchMideaDefaultStep(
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
                    MIDEA_DEFAULT_ON_LOG_TAG,
                    "[$climateEntityId][$step] $domain/$service ($targetDesc) -> http=${res.statusCode} canal=${res.channel}",
                )
                res.statusCode in 200..299
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                val httpCode = (err as? HaApiClient.HttpStatusException)?.statusCode?.toString() ?: "N/A"
                Log.w(
                    MIDEA_DEFAULT_ON_LOG_TAG,
                    "[$climateEntityId][$step] $domain/$service ($targetDesc) -> http=$httpCode error=${err.message}",
                )
                false
            },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(
            MIDEA_DEFAULT_ON_LOG_TAG,
            "[$climateEntityId][$step] $domain/$service ($targetDesc) -> error=${e.javaClass.simpleName}: ${e.message}",
        )
        false
    }
}

private suspend fun applyMideaFanSpeedOnePercent(
    client: HaApiClient,
    climateEntityId: String,
    metadata: MideaDeviceMetadata,
    climateState: EntityState?,
    phase: String,
): Boolean {
    var fanAttrSucceeded = false
    var fanNumberSucceeded = false

    val mideaDeviceId = metadata.mideaDeviceId
    if (mideaDeviceId != null) {
        fanAttrSucceeded = dispatchMideaDefaultStep(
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
        fanNumberSucceeded = dispatchMideaDefaultStep(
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
        return dispatchMideaDefaultStep(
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

private suspend fun applyMideaIndirectWindOn(
    client: HaApiClient,
    climateEntityId: String,
    metadata: MideaDeviceMetadata,
    phase: String,
): Boolean {
    var anySucceeded = false

    val mideaDeviceId = metadata.mideaDeviceId
    if (mideaDeviceId != null) {
        if (
            dispatchMideaDefaultStep(
                climateEntityId = climateEntityId,
                step = "$phase-indirect-attr",
                domain = "midea_ac_lan",
                service = "set_attribute",
                targetDesc = "device_id=$mideaDeviceId, indirect_wind=true",
            ) {
                client.callMideaSetAttributeWithResult(
                    mideaDeviceId = mideaDeviceId,
                    attribute = "indirect_wind",
                    value = true,
                )
            }
        ) {
            anySucceeded = true
        }
    }

    metadata.indirectWindSwitchIds.forEach { switchId ->
        if (
            dispatchMideaDefaultStep(
                climateEntityId = climateEntityId,
                step = "$phase-indirect-sw",
                domain = "switch",
                service = "turn_on",
                targetDesc = "entity=$switchId",
            ) {
                client.callServiceWithResult(
                    domain = "switch",
                    service = "turn_on",
                    entityId = switchId,
                )
            }
        ) {
            anySucceeded = true
        }
    }

    return anySucceeded
}

private suspend fun applyDefaultOnProfileToUnit(
    client: HaApiClient,
    climateEntityId: String,
    metadata: MideaDeviceMetadata,
    initialStates: Map<String, EntityState>,
) {
    val climateState = initialStates[climateEntityId]
    val swingOff = HaEntitiesConfig.resolveSwingOffMode(climateState)
    val presetNone = HaEntitiesConfig.resolvePresetNoneMode(climateState)

    Log.i(
        MIDEA_DEFAULT_ON_LOG_TAG,
        "[$climateEntityId] Secuencia ON | midea_device_id=${metadata.mideaDeviceId ?: "none"} | fan_num=${metadata.fanSpeedNumberId ?: "none"} | indirect_sw=${metadata.indirectWindSwitchIds.joinToString(",").ifEmpty { "none" }} | swing_off=${swingOff ?: "none"} | preset_none=${presetNone ?: "none"}",
    )

    // a) Encender en frío -> esperar 450 ms
    dispatchMideaDefaultStep(
        climateEntityId = climateEntityId,
        step = "a-hvac",
        domain = "climate",
        service = "set_hvac_mode",
        targetDesc = "entity=$climateEntityId, hvac_mode=cool",
    ) {
        client.callMideaClimateSilentlyWithResult(
            climateEntityId = climateEntityId,
            service = "set_hvac_mode",
            payload = mapOf("hvac_mode" to "cool"),
            syncedStates = initialStates,
        )
    }
    delay(MIDEA_AFTER_HVAC_DELAY_MS)

    // b) Fijar temperatura en 24.0 °C -> esperar 900 ms
    dispatchMideaDefaultStep(
        climateEntityId = climateEntityId,
        step = "b-temp",
        domain = "climate",
        service = "set_temperature",
        targetDesc = "entity=$climateEntityId, temp=$MIDEA_DEFAULT_COOL_TEMP, hvac_mode=cool",
    ) {
        client.callServiceWithResult(
            domain = "climate",
            service = "set_temperature",
            entityId = climateEntityId,
            payload = mapOf(
                "temperature" to MIDEA_DEFAULT_COOL_TEMP,
                "hvac_mode" to "cool",
            ),
        )
    }
    delay(MIDEA_AFTER_TEMP_DELAY_MS)

    // c) Fijar ventilador exacto al 1% (NO dejar en Auto) -> esperar 450 ms
    applyMideaFanSpeedOnePercent(
        client = client,
        climateEntityId = climateEntityId,
        metadata = metadata,
        climateState = climateState,
        phase = "c",
    )
    delay(MIDEA_AFTER_FAN_DELAY_MS)

    // d) Activar "Evitar viento directo" (indirect_wind) -> esperar 350 ms
    applyMideaIndirectWindOn(
        client = client,
        climateEntityId = climateEntityId,
        metadata = metadata,
        phase = "d",
    )
    delay(MIDEA_AFTER_INDIRECT_WIND_DELAY_MS)

    // e) Desactivar swing y modos secundarios
    if (swingOff != null) {
        dispatchMideaDefaultStep(
            climateEntityId = climateEntityId,
            step = "e-swing",
            domain = "climate",
            service = "set_swing_mode",
            targetDesc = "entity=$climateEntityId, swing_mode=$swingOff",
        ) {
            client.callServiceWithResult(
                domain = "climate",
                service = "set_swing_mode",
                entityId = climateEntityId,
                payload = mapOf("swing_mode" to swingOff),
            )
        }
    }
    if (presetNone != null) {
        dispatchMideaDefaultStep(
            climateEntityId = climateEntityId,
            step = "e-preset",
            domain = "climate",
            service = "set_preset_mode",
            targetDesc = "entity=$climateEntityId, preset_mode=$presetNone",
        ) {
            client.callServiceWithResult(
                domain = "climate",
                service = "set_preset_mode",
                entityId = climateEntityId,
                payload = mapOf("preset_mode" to presetNone),
            )
        }
    }

    val mideaDeviceId = metadata.mideaDeviceId
    if (mideaDeviceId != null) {
        HaEntitiesConfig.MIDEA_SECONDARY_OFF_ATTRIBUTES.forEach { attr ->
            dispatchMideaDefaultStep(
                climateEntityId = climateEntityId,
                step = "e-attr-$attr",
                domain = "midea_ac_lan",
                service = "set_attribute",
                targetDesc = "device_id=$mideaDeviceId, $attr=false",
            ) {
                client.callMideaSetAttributeWithResult(
                    mideaDeviceId = mideaDeviceId,
                    attribute = attr,
                    value = false,
                )
            }
        }
    }

    metadata.secondarySwitchIds
        .filter { switchId -> initialStates[switchId]?.state?.trim()?.equals("on", ignoreCase = true) == true }
        .forEach { switchId ->
            dispatchMideaDefaultStep(
                climateEntityId = climateEntityId,
                step = "e-secondary-sw",
                domain = "switch",
                service = "turn_off",
                targetDesc = "entity=$switchId",
            ) {
                client.callServiceWithResult(
                    domain = "switch",
                    service = "turn_off",
                    entityId = switchId,
                )
            }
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
        val effectiveZone = resolveEffectiveClimateZone(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        val isAllMode = isAllClimateZone(effectiveZone)
        val targets = resolveTargetClimateUnits(snapshot, effectiveZone)
        if (targets.isEmpty()) return

        // If all targets are currently OFF and user taps "Frío", apply the 24.0 C default-on profile.
        // Never re-apply this profile when any target is already ON or for other modes.
        if (mode.equals("cool", ignoreCase = true) && targets.none { it.isOn }) {
            val client = HaApiClient(appContext)
            val turnOnTargets = resolveTargetClimateUnits(
                entities = snapshot.entities,
                zone = effectiveZone,
                includeAllSlotsWhenAll = isAllMode,
            )
            if (turnOnTargets.isEmpty()) return
            ensureRealtimeRunning(appContext)
            val job = MideaDefaultOnCoordinator.launchExclusive {
                val needsPostDelay = turnOnTargetsWithDefaultProfile(
                    client = client,
                    targets = turnOnTargets,
                    cachedStates = snapshot.entities,
                    isAllMode = isAllMode,
                )
                if (needsPostDelay) {
                    delay(400L)
                }
                HaSyncWorker.syncNow(appContext)
            }
            withTimeoutOrNull(MIDEA_BROADCAST_AWAIT_MS) {
                job.join()
            }
            return
        }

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

class ClimateToggleIndirectWindAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val snapshot = WidgetStateStore(appContext).getSnapshot()
        val effectiveZone = resolveEffectiveClimateZone(snapshot, parameters[HaWidgetActionKeys.CLIMATE_ZONE])
        val targets = resolveTargetClimateUnits(snapshot, effectiveZone)
        if (targets.isEmpty()) return

        val activeTargets = targets.filter { it.isOn }.ifEmpty { targets }
        val currentlyOn = activeTargets.any { unit ->
            val attr = snapshot.entities[unit.entityId]?.attributes?.get("indirect_wind")?.trim()?.lowercase()
            if (attr == "true" || attr == "on") {
                true
            } else {
                HaEntitiesConfig.resolveMideaAuxSwitches(unit.entityId, snapshot.entities)
                    .indirectWindSwitches
                    .any { it.state.trim().equals("on", ignoreCase = true) }
            }
        }
        val desiredOn = !currentlyOn

        val client = HaApiClient(appContext)
        val metadataByEntity = client.resolveMideaDeviceMetadata(
            climateEntityIds = activeTargets.map { it.entityId },
            cachedStates = snapshot.entities,
        )

        var anySuccess = false
        coroutineScope {
            activeTargets.map { target ->
                async {
                    val metadata = metadataByEntity[target.entityId]
                        ?: HaEntitiesConfig.buildFallbackMideaDeviceMetadata(target.entityId, snapshot.entities)
                    var unitSuccess = false
                    metadata.mideaDeviceId?.let { devId ->
                        if (client.callMideaSetAttributeWithResult(devId, "indirect_wind", desiredOn).isSuccess) {
                            unitSuccess = true
                        }
                    }
                    val swService = if (desiredOn) "turn_on" else "turn_off"
                    metadata.indirectWindSwitchIds.forEach { switchId ->
                        if (client.callServiceWithResult("switch", swService, switchId).isSuccess) {
                            unitSuccess = true
                        }
                    }
                    unitSuccess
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
