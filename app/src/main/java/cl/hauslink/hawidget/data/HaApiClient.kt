package cl.hauslink.hawidget.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class EntityState(
    val entityId: String,
    val state: String,
    val attributes: Map<String, String>,
)

data class ServiceCallResult(
    val channel: String,
    val endpointUrl: String,
    val servicePath: String,
    val statusCode: Int,
    val responseBody: String,
    val localFallbackReason: String? = null,
)

class HaApiClient private constructor(
    private val appContext: Context?,
    private val settingsProvider: suspend () -> AppSettings,
) {
    constructor(settingsProvider: suspend () -> AppSettings) : this(
        appContext = null,
        settingsProvider = settingsProvider,
    )

    constructor(settingsStore: SettingsStore) : this(
        appContext = null,
        settingsProvider = { settingsStore.getSettings() },
    )

    constructor(
        context: Context,
        settingsStore: SettingsStore = SettingsStore(context.applicationContext),
    ) : this(
        appContext = context.applicationContext,
        settingsProvider = { settingsStore.getSettings() },
    )

    @Volatile
    var lastChannel: String? = null
        private set

    @Volatile
    var lastAttemptedUrl: String? = null
        private set

    @Volatile
    var lastLocalFallbackReason: String? = null
        private set

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder().build()
    }

    private val localClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(LOCAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(LOCAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(LOCAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    private val externalClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(EXTERNAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(EXTERNAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(EXTERNAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun checkConnection(): Result<String> {
        return executeWithFallback(
            path = "/api/",
            method = HttpMethod.GET,
        ) { channel, _, _ ->
            channel
        }
    }

    suspend fun getStates(): Result<List<EntityState>> {
        return executeWithFallback(
            path = "/api/states",
            method = HttpMethod.GET,
        ) { _, response, _ ->
            parseStates(response.body)
        }
    }

    suspend fun getEntityState(entityId: String): Result<EntityState> {
        val cleanEntityId = entityId.trim()
        return executeWithFallback(
            path = "/api/states/$cleanEntityId",
            method = HttpMethod.GET,
        ) { _, response, _ ->
            parseState(response.body)
                ?: throw IllegalStateException("Invalid state payload for $cleanEntityId")
        }
    }

    /**
     * Ensures Midea prompt_tone and screen_display are off before dispatching a climate service call.
     */
    suspend fun callMideaClimateSilently(
        climateEntityId: String,
        service: String,
        payload: Map<String, Any> = emptyMap(),
        syncedStates: Map<String, EntityState> = emptyMap(),
    ): Result<Unit> {
        return callMideaClimateSilentlyWithResult(
            climateEntityId = climateEntityId,
            service = service,
            payload = payload,
            syncedStates = syncedStates,
        ).map { Unit }
    }

    /**
     * Ensures Midea prompt_tone and screen_display are off before dispatching a climate service call,
     * returning the underlying HTTP result metadata.
     */
    suspend fun callMideaClimateSilentlyWithResult(
        climateEntityId: String,
        service: String,
        payload: Map<String, Any> = emptyMap(),
        syncedStates: Map<String, EntityState> = emptyMap(),
    ): Result<ServiceCallResult> {
        val cleanEntityId = climateEntityId.trim()
        val cleanService = service.trim()

        val silenceAttempt = withTimeoutOrNull(MIDEA_SILENCE_TIMEOUT_MS) {
            try {
                ensureMideaSilence(cleanEntityId, syncedStates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(
                    MIDEA_SILENCE_LOG_TAG,
                    "Error silenciando $cleanEntityId antes de climate/$cleanService: ${e.message}",
                    e,
                )
                false
            }
        }

        when (silenceAttempt) {
            null -> Log.w(
                MIDEA_SILENCE_LOG_TAG,
                "Timeout (${MIDEA_SILENCE_TIMEOUT_MS}ms) silenciando $cleanEntityId; ejecutando climate/$cleanService igualmente.",
            )
            true -> delay(MIDEA_SILENCE_DELAY_MS)
            false -> Unit
        }

        return callServiceWithResult(
            domain = "climate",
            service = cleanService,
            entityId = cleanEntityId,
            payload = payload,
        )
    }

    suspend fun callServiceWithResult(
        domain: String,
        service: String,
        entityId: String,
        payload: Map<String, Any> = emptyMap(),
    ): Result<ServiceCallResult> {
        return callServiceWithResult(
            domain = domain,
            service = service,
            payloadJson = buildServicePayloadJson(entityId.trim(), payload),
        )
    }

    suspend fun callService(
        domain: String,
        service: String,
        payloadJson: String,
    ): Result<Unit> {
        return callServiceWithResult(
            domain = domain,
            service = service,
            payloadJson = payloadJson,
        ).map { Unit }
    }

    suspend fun callServiceWithResult(
        domain: String,
        service: String,
        payloadJson: String,
    ): Result<ServiceCallResult> {
        val servicePath = "/api/services/${domain.trim()}/${service.trim()}"
        return executeWithFallback(
            path = servicePath,
            method = HttpMethod.POST,
            jsonBody = payloadJson,
        ) { channel, response, localFallbackReason ->
            ServiceCallResult(
                channel = channel,
                endpointUrl = response.endpointUrl,
                servicePath = servicePath,
                statusCode = response.statusCode,
                responseBody = response.body,
                localFallbackReason = localFallbackReason,
            )
        }
    }

    /**
     * Dispatches a Home Assistant service call using short LAN -> external timeouts and a shared
     * OkHttp connection pool so rapid consecutive gate taps do not stall behind long timeouts.
     */
    suspend fun callServiceWithShortTimeout(
        domain: String,
        service: String,
        payloadJson: String,
    ): Result<ServiceCallResult> {
        val servicePath = "/api/services/${domain.trim()}/${service.trim()}"
        return executeWithFallback(
            path = servicePath,
            method = HttpMethod.POST,
            jsonBody = payloadJson,
            localHttpClient = fastLocalClient,
            externalHttpClient = fastExternalClient,
        ) { channel, response, localFallbackReason ->
            ServiceCallResult(
                channel = channel,
                endpointUrl = response.endpointUrl,
                servicePath = servicePath,
                statusCode = response.statusCode,
                responseBody = response.body,
                localFallbackReason = localFallbackReason,
            )
        }
    }

    /**
     * Dispatches `POST /api/services/midea_ac_lan/set_attribute`, encoding `device_id` as a JSON
     * Long integer whenever it is purely numeric.
     */
    suspend fun callMideaSetAttributeWithResult(
        mideaDeviceId: String,
        attribute: String,
        value: Any,
    ): Result<ServiceCallResult> {
        val cleanDeviceId = mideaDeviceId.trim()
        val numericDeviceId = cleanDeviceId
            .takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?.toLongOrNull()
        val payloadJson = buildJsonObject {
            if (numericDeviceId != null) {
                put("device_id", numericDeviceId)
            } else {
                put("device_id", cleanDeviceId)
            }
            put("attribute", attribute.trim())
            put("value", toJsonElement(value))
        }.toString()
        return callServiceWithResult(
            domain = "midea_ac_lan",
            service = "set_attribute",
            payloadJson = payloadJson,
        )
    }

    /**
     * Resolves real `midea_ac_lan` device IDs and sibling entities for the target climate entities
     * via `POST /api/template` (LAN -> external fallback), cached in memory and SharedPreferences,
     * with fallback to `GET /api/states` if `/api/template` fails.
     */
    suspend fun resolveMideaDeviceMetadata(
        climateEntityIds: List<String>,
        cachedStates: Map<String, EntityState> = emptyMap(),
        forceRefresh: Boolean = false,
    ): Map<String, MideaDeviceMetadata> {
        val cleanIds = climateEntityIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (cleanIds.isEmpty()) return emptyMap()

        loadPersistedMideaMetadataCacheIfNeeded()

        val now = System.currentTimeMillis()
        val resolved = linkedMapOf<String, MideaDeviceMetadata>()
        val missingIds = mutableListOf<String>()

        if (!forceRefresh) {
            cleanIds.forEach { entityId ->
                val cached = mideaMetadataMemoryCache[entityId]
                if (cached != null &&
                    (now - cached.cachedAtMillis) <= MIDEA_METADATA_CACHE_TTL_MS &&
                    (cached.metadata.mideaDeviceId != null || cached.metadata.siblingEntities.isNotEmpty())
                ) {
                    resolved[entityId] = cached.metadata
                } else {
                    missingIds.add(entityId)
                }
            }
        } else {
            missingIds.addAll(cleanIds)
        }

        if (missingIds.isEmpty()) {
            Log.i(
                MIDEA_DEFAULT_ON_LOG_TAG,
                "Metadata Midea desde cache (${resolved.size}/${cleanIds.size}): " +
                    resolved.values.joinToString(" | ") {
                        "${it.climateEntityId}->device_id=${it.mideaDeviceId ?: "none"},fanNum=${it.fanSpeedNumberId ?: "none"},indirect=${it.indirectWindSwitchIds.joinToString(",").ifEmpty { "none" }}"
                    },
            )
            return resolved
        }

        val templatePayload = buildJsonObject {
            put("template", buildMideaMetadataTemplate(missingIds))
        }.toString()

        val templateResult = executeWithFallback(
            path = "/api/template",
            method = HttpMethod.POST,
            jsonBody = templatePayload,
        ) { channel, response, localFallbackReason ->
            ServiceCallResult(
                channel = channel,
                endpointUrl = response.endpointUrl,
                servicePath = "/api/template",
                statusCode = response.statusCode,
                responseBody = response.body,
                localFallbackReason = localFallbackReason,
            )
        }

        val unresolvedIds = mutableListOf<String>()
        templateResult.fold(
            onSuccess = { response ->
                val parsed = parseMideaMetadataTemplateResponse(
                    rawBody = response.responseBody,
                    requestedIds = missingIds,
                )
                if (parsed.isEmpty()) {
                    Log.w(
                        MIDEA_DEFAULT_ON_LOG_TAG,
                        "POST /api/template http=${response.statusCode} canal=${response.channel} devolvio JSON vacio o invalido; aplicando fallback GET /api/states.",
                    )
                    unresolvedIds.addAll(missingIds)
                } else {
                    val persistUpdates = mutableListOf<MideaDeviceMetadata>()
                    missingIds.forEach { entityId ->
                        val meta = parsed[entityId]
                        if (meta != null && (meta.mideaDeviceId != null || meta.siblingEntities.isNotEmpty())) {
                            resolved[entityId] = meta
                            persistUpdates.add(meta)
                        } else {
                            unresolvedIds.add(entityId)
                        }
                    }
                    if (persistUpdates.isNotEmpty()) {
                        cacheMideaMetadataEntries(persistUpdates, now)
                    }
                    Log.i(
                        MIDEA_DEFAULT_ON_LOG_TAG,
                        "POST /api/template http=${response.statusCode} canal=${response.channel} resueltos=${persistUpdates.size}/${missingIds.size}: " +
                            persistUpdates.joinToString(" | ") {
                                "${it.climateEntityId}->device_id=${it.mideaDeviceId ?: "none"},fanNum=${it.fanSpeedNumberId ?: "none"},indirect=${it.indirectWindSwitchIds.joinToString(",").ifEmpty { "none" }},sec=${it.secondarySwitchIds.size}"
                            },
                    )
                }
            },
            onFailure = { error ->
                if (error is CancellationException) throw error
                val httpCode = (error as? HttpStatusException)?.statusCode?.toString() ?: "N/A"
                Log.w(
                    MIDEA_DEFAULT_ON_LOG_TAG,
                    "POST /api/template fallo http=$httpCode error=${error.message}; usando fallback GET /api/states.",
                )
                unresolvedIds.addAll(missingIds)
            },
        )

        if (unresolvedIds.isNotEmpty()) {
            val fallbackStates = getStates().fold(
                onSuccess = { freshStates ->
                    Log.i(
                        MIDEA_DEFAULT_ON_LOG_TAG,
                        "Fallback metadata GET /api/states http=200 entidades=${freshStates.size} canal=${lastChannel ?: "?"}",
                    )
                    cachedStates + freshStates.associateBy { it.entityId }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    val httpCode = (error as? HttpStatusException)?.statusCode?.toString() ?: "N/A"
                    Log.w(
                        MIDEA_DEFAULT_ON_LOG_TAG,
                        "Fallback metadata GET /api/states fallo http=$httpCode error=${error.message}; usando estados en cache.",
                    )
                    cachedStates
                },
            )

            unresolvedIds.forEach { entityId ->
                val fallbackMeta = HaEntitiesConfig.buildFallbackMideaDeviceMetadata(
                    climateEntityId = entityId,
                    states = fallbackStates,
                )
                resolved[entityId] = fallbackMeta
                Log.i(
                    MIDEA_DEFAULT_ON_LOG_TAG,
                    "Fallback metadata [$entityId] -> device_id=${fallbackMeta.mideaDeviceId ?: "none"},fanNum=${fallbackMeta.fanSpeedNumberId ?: "none"},indirect=${fallbackMeta.indirectWindSwitchIds.joinToString(",").ifEmpty { "none" }}",
                )
            }
        }

        return resolved
    }

    private suspend fun <T> executeWithFallback(
        path: String,
        method: HttpMethod,
        jsonBody: String? = null,
        localHttpClient: OkHttpClient = localClient,
        externalHttpClient: OkHttpClient = externalClient,
        parser: (channel: String, response: HttpResponseData, localFallbackReason: String?) -> T,
    ): Result<T> = withContext(Dispatchers.IO) {
        lastLocalFallbackReason = null
        val settings = try {
            settingsProvider()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }

        val token = settings.haToken.trim()
        if (token.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Falta el token de acceso de Home Assistant.")
            )
        }

        val localUrl = settings.haLocalUrl.trim().trimEnd('/')
        val externalUrl = settings.haExternalUrl.trim().trimEnd('/')

        if (localUrl.isEmpty() && externalUrl.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("No hay URL local ni externa configurada para Home Assistant.")
            )
        }

        var localFallbackReason: String? = null
        if (localUrl.isNotEmpty()) {
            try {
                val response = executeRequest(
                    client = localHttpClient,
                    baseUrl = localUrl,
                    path = path,
                    token = token,
                    method = method,
                    jsonBody = jsonBody,
                    channel = CHANNEL_LOCAL,
                )
                lastChannel = CHANNEL_LOCAL
                return@withContext Result.success(parser(CHANNEL_LOCAL, response, null))
            } catch (e: CancellationException) {
                throw e
            } catch (localError: IOException) {
                if (externalUrl.isEmpty()) {
                    return@withContext Result.failure(localError)
                }
                localFallbackReason = "${localError.javaClass.simpleName}: ${localError.message ?: "I/O error"}"
                lastLocalFallbackReason = localFallbackReason
            } catch (localHttpError: HttpStatusException) {
                if (externalUrl.isNotEmpty() && localHttpError.statusCode >= 500) {
                    localFallbackReason = "HTTP ${localHttpError.statusCode}"
                    lastLocalFallbackReason = localFallbackReason
                } else {
                    return@withContext Result.failure(localHttpError)
                }
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
        }

        return@withContext try {
            val response = executeRequest(
                client = externalHttpClient,
                baseUrl = externalUrl,
                path = path,
                token = token,
                method = method,
                jsonBody = jsonBody,
                channel = CHANNEL_EXTERNAL,
            )
            lastChannel = CHANNEL_EXTERNAL
            Result.success(parser(CHANNEL_EXTERNAL, response, localFallbackReason))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun executeRequest(
        client: OkHttpClient,
        baseUrl: String,
        path: String,
        token: String,
        method: HttpMethod,
        jsonBody: String?,
        channel: String,
    ): HttpResponseData {
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        val fullUrl = "$baseUrl$normalizedPath"
        lastAttemptedUrl = fullUrl
        val requestBuilder = Request.Builder()
            .url(fullUrl)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")

        when (method) {
            HttpMethod.GET -> requestBuilder.get()
            HttpMethod.POST -> {
                val body = (jsonBody ?: "{}").toRequestBody(JSON_MEDIA_TYPE)
                requestBuilder.post(body)
            }
        }

        client.newCall(requestBuilder.build()).execute().use { response ->
            val responseBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw HttpStatusException(
                    statusCode = response.code,
                    statusMessage = response.message,
                    responseBody = responseBody,
                    endpointUrl = fullUrl,
                    channel = channel,
                )
            }
            return HttpResponseData(
                statusCode = response.code,
                body = responseBody,
                endpointUrl = fullUrl,
            )
        }
    }

    private suspend fun ensureMideaSilence(
        climateEntityId: String,
        syncedStates: Map<String, EntityState>,
    ): Boolean {
        val targets = HaEntitiesConfig.resolveMideaSilenceTargets(climateEntityId) ?: return false
        var sentSilenceCommand = false
        var cachedClimateState: EntityState? = syncedStates[climateEntityId]
        var fetchedClimateState = false

        val silencePairs = listOf(
            "prompt_tone" to targets.promptToneSwitchId,
            "screen_display" to targets.screenDisplaySwitchId,
        )

        for ((attributeName, switchEntityId) in silencePairs) {
            val syncedSwitch = syncedStates[switchEntityId]
            val switchStateResult = if (syncedSwitch != null) {
                Result.success(syncedSwitch)
            } else {
                getEntityState(switchEntityId)
            }

            if (switchStateResult.isSuccess) {
                val switchState = switchStateResult.getOrNull() ?: continue
                val normalized = switchState.state.trim().lowercase()
                when (normalized) {
                    "off" -> Unit
                    "", "unavailable", "unknown" -> {
                        Log.w(
                            MIDEA_SILENCE_LOG_TAG,
                            "Switch $switchEntityId en estado '$normalized' para $climateEntityId; omitiendo turn_off.",
                        )
                    }
                    else -> {
                        val turnOffResult = callService(
                            domain = "switch",
                            service = "turn_off",
                            payloadJson = buildJsonObject { put("entity_id", switchEntityId) }.toString(),
                        )
                        if (turnOffResult.isSuccess) {
                            sentSilenceCommand = true
                        } else {
                            val err = turnOffResult.exceptionOrNull()
                            if (err is CancellationException) throw err
                            Log.w(
                                MIDEA_SILENCE_LOG_TAG,
                                "Fallo switch.turn_off en $switchEntityId: ${err?.message}",
                            )
                        }
                    }
                }
                continue
            }

            val lookupError = switchStateResult.exceptionOrNull()
            if (lookupError is CancellationException) throw lookupError

            if (lookupError is HttpStatusException && lookupError.statusCode == 404 && targets.mideaDeviceId != null) {
                if (cachedClimateState?.attributes?.containsKey(attributeName) != true && !fetchedClimateState) {
                    val climateResult = getEntityState(climateEntityId)
                    val climateError = climateResult.exceptionOrNull()
                    if (climateError is CancellationException) throw climateError
                    cachedClimateState = climateResult.getOrNull() ?: cachedClimateState
                    fetchedClimateState = true
                }

                val attrValue = cachedClimateState?.attributes?.get(attributeName)?.trim()?.lowercase()
                if (!attrValue.isNullOrBlank() && attrValue != "null" && attrValue != "false") {
                    val attrResult = callMideaSetAttributeWithResult(
                        mideaDeviceId = targets.mideaDeviceId,
                        attribute = attributeName,
                        value = false,
                    )
                    if (attrResult.isSuccess) {
                        sentSilenceCommand = true
                    } else {
                        val err = attrResult.exceptionOrNull()
                        if (err is CancellationException) throw err
                        Log.w(
                            MIDEA_SILENCE_LOG_TAG,
                            "Fallo midea_ac_lan.set_attribute ($attributeName=false) para $climateEntityId: ${err?.message}",
                        )
                    }
                }
            } else {
                Log.w(
                    MIDEA_SILENCE_LOG_TAG,
                    "No se pudo consultar $switchEntityId para $climateEntityId: ${lookupError?.message}",
                )
            }
        }

        return sentSilenceCommand
    }

    private fun buildMideaMetadataTemplate(climateEntityIds: List<String>): String {
        val targetsArrayJson = buildJsonArray {
            climateEntityIds.forEach { add(JsonPrimitive(it)) }
        }.toString()
        return buildString {
            append("{% set targets = ")
            append(targetsArrayJson)
            append(" %}")
            append("{% set out = namespace(items=[]) %}")
            append("{% for eid in targets %}")
            append("{% set dev = device_id(eid) %}")
            append("{% set m = namespace(id=none, siblings=[]) %}")
            append("{% if dev %}")
            append("{% set idents = device_attr(dev, 'identifiers') or [] %}")
            append("{% for ident in idents %}")
            append("{% if (ident | length) >= 2 and (ident[0] | string | lower) == 'midea_ac_lan' %}")
            append("{% set m.id = ident[1] | string %}")
            append("{% endif %}")
            append("{% endfor %}")
            append("{% set raw_siblings = device_entities(dev) %}")
            append("{% if raw_siblings %}")
            append("{% set m.siblings = raw_siblings | list %}")
            append("{% endif %}")
            append("{% endif %}")
            append("{% set out.items = out.items + [{'entity_id': eid, 'midea_device_id': m.id, 'sibling_entities': m.siblings}] %}")
            append("{% endfor %}")
            append("{{ out.items | tojson }}")
        }
    }

    private fun parseMideaMetadataTemplateResponse(
        rawBody: String,
        requestedIds: List<String>,
    ): Map<String, MideaDeviceMetadata> {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return emptyMap()

        val root = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() ?: return emptyMap()
        val parsed = linkedMapOf<String, MideaDeviceMetadata>()

        fun parseItem(entityId: String, obj: JsonObject) {
            val cleanId = entityId.trim()
            if (cleanId.isEmpty()) return
            val rawDeviceId = (obj["midea_device_id"] as? JsonPrimitive)?.contentOrNull
            val resolvedDeviceId = HaEntitiesConfig.normalizeMideaDeviceId(rawDeviceId)

            val siblings = (obj["sibling_entities"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()

            parsed[cleanId] = HaEntitiesConfig.classifyMideaDeviceMetadata(
                climateEntityId = cleanId,
                mideaDeviceId = resolvedDeviceId,
                siblingEntities = siblings,
            )
        }

        when (root) {
            is JsonArray -> {
                root.forEach { element ->
                    val obj = element as? JsonObject ?: return@forEach
                    val entityId = (obj["entity_id"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                    parseItem(entityId, obj)
                }
            }
            is JsonObject -> {
                val requestedSet = requestedIds.toSet()
                root.forEach { (key, element) ->
                    val obj = element as? JsonObject ?: return@forEach
                    if (key in requestedSet || key.startsWith("climate.")) {
                        parseItem(key, obj)
                    }
                }
            }
            else -> Unit
        }
        return parsed
    }

    private fun loadPersistedMideaMetadataCacheIfNeeded() {
        val ctx = appContext ?: return
        synchronized(mideaMetadataCacheLock) {
            if (mideaMetadataCacheLoadedFromPrefs) return
            mideaMetadataCacheLoadedFromPrefs = true
            val prefs = ctx.getSharedPreferences(MIDEA_METADATA_PREFS_NAME, Context.MODE_PRIVATE)
            val rawJson = prefs.getString(MIDEA_METADATA_PREFS_KEY, null)?.trim().orEmpty()
            if (rawJson.isEmpty()) return
            val array = runCatching { Json.parseToJsonElement(rawJson) as? JsonArray }.getOrNull() ?: return
            array.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val climateId = (obj["climate_entity_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (climateId.isEmpty()) return@forEach
                val deviceId = (obj["midea_device_id"] as? JsonPrimitive)?.contentOrNull
                val siblings = (obj["sibling_entities"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                val cachedAt = (obj["cached_at_ms"] as? JsonPrimitive)?.longOrNull ?: 0L
                val metadata = HaEntitiesConfig.classifyMideaDeviceMetadata(
                    climateEntityId = climateId,
                    mideaDeviceId = deviceId,
                    siblingEntities = siblings,
                )
                mideaMetadataMemoryCache[climateId] = CachedMideaMetadataEntry(
                    metadata = metadata,
                    cachedAtMillis = cachedAt,
                )
            }
        }
    }

    private fun cacheMideaMetadataEntries(
        entries: List<MideaDeviceMetadata>,
        cachedAtMillis: Long,
    ) {
        synchronized(mideaMetadataCacheLock) {
            entries.forEach { metadata ->
                mideaMetadataMemoryCache[metadata.climateEntityId] = CachedMideaMetadataEntry(
                    metadata = metadata,
                    cachedAtMillis = cachedAtMillis,
                )
            }
            val ctx = appContext ?: return
            val encoded = buildJsonArray {
                mideaMetadataMemoryCache.values.forEach { entry ->
                    add(
                        buildJsonObject {
                            put("climate_entity_id", entry.metadata.climateEntityId)
                            if (entry.metadata.mideaDeviceId != null) {
                                put("midea_device_id", entry.metadata.mideaDeviceId)
                            } else {
                                put("midea_device_id", JsonNull)
                            }
                            put(
                                "sibling_entities",
                                buildJsonArray {
                                    entry.metadata.siblingEntities.forEach { add(JsonPrimitive(it)) }
                                },
                            )
                            put("cached_at_ms", entry.cachedAtMillis)
                        },
                    )
                }
            }.toString()
            ctx.getSharedPreferences(MIDEA_METADATA_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(MIDEA_METADATA_PREFS_KEY, encoded)
                .apply()
        }
    }

    private data class CachedMideaMetadataEntry(
        val metadata: MideaDeviceMetadata,
        val cachedAtMillis: Long,
    )

    private fun buildServicePayloadJson(
        climateEntityId: String,
        payload: Map<String, Any>,
    ): String = buildJsonObject {
        payload.forEach { (key, value) ->
            if (key != "entity_id") {
                put(key, toJsonElement(value))
            }
        }
        put("entity_id", climateEntityId)
    }.toString()

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Iterable<*> -> buildJsonArray { value.forEach { add(toJsonElement(it)) } }
        is Array<*> -> buildJsonArray { value.forEach { add(toJsonElement(it)) } }
        is Map<*, *> -> buildJsonObject {
            value.forEach { (k, v) ->
                if (k != null) {
                    put(k.toString(), toJsonElement(v))
                }
            }
        }
        else -> JsonPrimitive(value.toString())
    }

    private fun parseStates(rawJson: String): List<EntityState> {
        val array = Json.parseToJsonElement(rawJson).jsonArray
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            parseStateObject(obj)
        }
    }

    private fun parseState(rawJson: String): EntityState? {
        val obj = Json.parseToJsonElement(rawJson) as? JsonObject ?: return null
        return parseStateObject(obj)
    }

    private fun parseStateObject(obj: JsonObject): EntityState? {
        val entityId = obj["entity_id"]?.jsonPrimitive?.content ?: return null
        val state = obj["state"]?.jsonPrimitive?.content.orEmpty()
        val attrsObj = obj["attributes"]?.jsonObject
        val attrs = buildMap {
            attrsObj?.forEach { (key, value) ->
                put(
                    key,
                    if (value is JsonPrimitive) value.content else value.toString(),
                )
            }
        }
        return EntityState(
            entityId = entityId,
            state = state,
            attributes = attrs,
        )
    }

    private data class HttpResponseData(
        val statusCode: Int,
        val body: String,
        val endpointUrl: String,
    )

    private enum class HttpMethod {
        GET,
        POST,
    }

    class HttpStatusException(
        val statusCode: Int,
        statusMessage: String,
        val responseBody: String,
        val endpointUrl: String = "",
        val channel: String = "",
    ) : Exception("HTTP $statusCode $statusMessage${if (responseBody.isNotBlank()) ": $responseBody" else ""}")

    companion object {
        const val CHANNEL_LOCAL = "Local"
        const val CHANNEL_EXTERNAL = "Externa"

        private const val LOCAL_CONNECT_TIMEOUT_MS = 1500L
        private const val LOCAL_READ_TIMEOUT_MS = 5000L
        private const val EXTERNAL_CONNECT_TIMEOUT_MS = 5000L
        private const val EXTERNAL_READ_TIMEOUT_MS = 10000L
        private const val FAST_LOCAL_CONNECT_TIMEOUT_MS = 1000L
        private const val FAST_LOCAL_READ_TIMEOUT_MS = 2000L
        private const val FAST_LOCAL_CALL_TIMEOUT_MS = 2500L
        private const val FAST_EXTERNAL_CONNECT_TIMEOUT_MS = 2000L
        private const val FAST_EXTERNAL_READ_TIMEOUT_MS = 2500L
        private const val FAST_EXTERNAL_CALL_TIMEOUT_MS = 3500L
        private const val MIDEA_SILENCE_LOG_TAG = "HaMideaSilence"
        private const val MIDEA_DEFAULT_ON_LOG_TAG = "HaMideaDefaultOn"
        private const val MIDEA_SILENCE_DELAY_MS = 200L
        private const val MIDEA_SILENCE_TIMEOUT_MS = 2500L
        private const val MIDEA_METADATA_PREFS_NAME = "ha_midea_device_metadata"
        private const val MIDEA_METADATA_PREFS_KEY = "entries_v1"
        private const val MIDEA_METADATA_CACHE_TTL_MS = 24L * 60L * 60L * 1000L

        private val mideaMetadataCacheLock = Any()
        private val mideaMetadataMemoryCache = ConcurrentHashMap<String, CachedMideaMetadataEntry>()
        @Volatile
        private var mideaMetadataCacheLoadedFromPrefs = false

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val fastBaseClient: OkHttpClient by lazy {
            OkHttpClient.Builder().build()
        }

        private val fastLocalClient: OkHttpClient by lazy {
            fastBaseClient.newBuilder()
                .connectTimeout(FAST_LOCAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(FAST_LOCAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(FAST_LOCAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(FAST_LOCAL_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
        }

        private val fastExternalClient: OkHttpClient by lazy {
            fastBaseClient.newBuilder()
                .connectTimeout(FAST_EXTERNAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(FAST_EXTERNAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(FAST_EXTERNAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(FAST_EXTERNAL_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
        }

        private val pingClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(LOCAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(LOCAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .build()
        }

        suspend fun resolveReachableUrl(
            localUrl: String,
            externalUrl: String,
        ): String? = withContext(Dispatchers.IO) {
            val cleanLocal = localUrl.trim().trimEnd('/')
            val cleanExternal = externalUrl.trim().trimEnd('/')

            if (cleanLocal.isEmpty()) {
                return@withContext cleanExternal.takeIf { it.isNotEmpty() }
            }

            val localReachable = try {
                val request = Request.Builder()
                    .url(cleanLocal)
                    .head()
                    .build()
                pingClient.newCall(request).execute().use { response ->
                    response.code < 500
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }

            when {
                localReachable -> cleanLocal
                cleanExternal.isNotEmpty() -> cleanExternal
                else -> cleanLocal
            }
        }
    }
}
