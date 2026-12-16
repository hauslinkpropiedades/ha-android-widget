package cl.hauslink.hawidget.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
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

class HaApiClient(
    private val settingsProvider: suspend () -> AppSettings,
) {
    constructor(settingsStore: SettingsStore) : this({ settingsStore.getSettings() })

    @Volatile
    var lastChannel: String? = null
        private set

    @Volatile
    var lastAttemptedUrl: String? = null
        private set

    @Volatile
    var lastLocalFallbackReason: String? = null
        private set

    private val baseClient = OkHttpClient.Builder().build()

    private val localClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(LOCAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(LOCAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(LOCAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private val externalClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(EXTERNAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(EXTERNAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(EXTERNAL_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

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

    private suspend fun <T> executeWithFallback(
        path: String,
        method: HttpMethod,
        jsonBody: String? = null,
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
                    client = localClient,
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
                client = externalClient,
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
                    val attrResult = callService(
                        domain = "midea_ac_lan",
                        service = "set_attribute",
                        payloadJson = buildJsonObject {
                            put("device_id", targets.mideaDeviceId)
                            put("attribute", attributeName)
                            put("value", false)
                        }.toString(),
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
        private const val MIDEA_SILENCE_LOG_TAG = "HaMideaSilence"
        private const val MIDEA_SILENCE_DELAY_MS = 200L
        private const val MIDEA_SILENCE_TIMEOUT_MS = 2500L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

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
