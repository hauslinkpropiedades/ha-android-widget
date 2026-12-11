package cl.hauslink.hawidget.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    private fun parseStates(rawJson: String): List<EntityState> {
        val array = Json.parseToJsonElement(rawJson).jsonArray
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val entityId = obj["entity_id"]?.jsonPrimitive?.content ?: return@mapNotNull null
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
            EntityState(
                entityId = entityId,
                state = state,
                attributes = attrs,
            )
        }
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
