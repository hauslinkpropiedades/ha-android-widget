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

class HaApiClient(
    private val settingsProvider: suspend () -> AppSettings,
) {
    constructor(settingsStore: SettingsStore) : this({ settingsStore.getSettings() })

    @Volatile
    var lastChannel: String? = null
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
        ) { channel, _ ->
            channel
        }
    }

    suspend fun getStates(): Result<List<EntityState>> {
        return executeWithFallback(
            path = "/api/states",
            method = HttpMethod.GET,
        ) { _, body ->
            parseStates(body)
        }
    }

    suspend fun callService(
        domain: String,
        service: String,
        payloadJson: String,
    ): Result<Unit> {
        return executeWithFallback(
            path = "/api/services/${domain.trim()}/${service.trim()}",
            method = HttpMethod.POST,
            jsonBody = payloadJson,
        ) { _, _ -> }
    }

    private suspend fun <T> executeWithFallback(
        path: String,
        method: HttpMethod,
        jsonBody: String? = null,
        parser: (channel: String, body: String) -> T,
    ): Result<T> = withContext(Dispatchers.IO) {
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

        if (localUrl.isNotEmpty()) {
            try {
                val body = executeRequest(
                    client = localClient,
                    baseUrl = localUrl,
                    path = path,
                    token = token,
                    method = method,
                    jsonBody = jsonBody,
                )
                lastChannel = CHANNEL_LOCAL
                return@withContext Result.success(parser(CHANNEL_LOCAL, body))
            } catch (e: CancellationException) {
                throw e
            } catch (localError: IOException) {
                if (externalUrl.isEmpty()) {
                    return@withContext Result.failure(localError)
                }
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }
        }

        return@withContext try {
            val body = executeRequest(
                client = externalClient,
                baseUrl = externalUrl,
                path = path,
                token = token,
                method = method,
                jsonBody = jsonBody,
            )
            lastChannel = CHANNEL_EXTERNAL
            Result.success(parser(CHANNEL_EXTERNAL, body))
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
    ): String {
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        val requestBuilder = Request.Builder()
            .url("$baseUrl$normalizedPath")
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
                throw HttpStatusException(response.code, response.message, responseBody)
            }
            return responseBody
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

    private enum class HttpMethod {
        GET,
        POST,
    }

    class HttpStatusException(
        val statusCode: Int,
        statusMessage: String,
        val responseBody: String,
    ) : Exception("HTTP $statusCode $statusMessage${if (responseBody.isNotBlank()) ": $responseBody" else ""}")

    companion object {
        const val CHANNEL_LOCAL = "Local"
        const val CHANNEL_EXTERNAL = "Externa"

        private const val LOCAL_CONNECT_TIMEOUT_MS = 1500L
        private const val LOCAL_READ_TIMEOUT_MS = 3000L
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
