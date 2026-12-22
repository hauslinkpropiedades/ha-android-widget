package cl.hauslink.hawidget.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import cl.hauslink.hawidget.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class UpdateReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val tagName: String,
    val releaseUrl: String,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: UpdateReleaseInfo) : UpdateCheckResult
    data class UpToDate(val latestVersionName: String, val latestVersionCode: Int) : UpdateCheckResult
}

object UpdateManager {

    const val GITHUB_OWNER = "hauslinkpropiedades"
    const val GITHUB_REPO = "ha-android-widget"
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val LATEST_RELEASE_WEB_URL =
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"

    private const val USER_AGENT = "ha-android-widget"
    private const val PREFS_NAME = "update_manager_prefs"
    private const val KEY_ETAG = "latest_release_etag"
    private const val KEY_CACHED_JSON = "latest_release_json"

    private val V03_TAG_REGEX = Regex("^v?0\\.3\\.(\\d+)$", RegexOption.IGNORE_CASE)
    private val SEMVER_TAG_REGEX = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)$", RegexOption.IGNORE_CASE)
    private val TAG_FROM_URL_REGEX = Regex("/releases/tag/([^/?#]+)")

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6000L, TimeUnit.MILLISECONDS)
            .readTimeout(15000L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val noRedirectClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun parseVersionCodeFromTag(tagName: String): Int {
        val cleanTag = tagName.trim()
        V03_TAG_REGEX.matchEntire(cleanTag)?.let { match ->
            val runNumber = match.groupValues[1].toIntOrNull() ?: 0
            return 10 + runNumber
        }
        SEMVER_TAG_REGEX.matchEntire(cleanTag)?.let { match ->
            val major = match.groupValues[1].toIntOrNull() ?: 0
            val minor = match.groupValues[2].toIntOrNull() ?: 0
            val patch = match.groupValues[3].toIntOrNull() ?: 0
            return if (major == 0 && minor > 3) {
                1000 + minor * 100 + patch
            } else {
                patch
            }
        }
        return 0
    }

    suspend fun checkForUpdate(context: Context): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val cachedEtag = prefs.getString(KEY_ETAG, null)?.trim().orEmpty()
            val cachedJson = prefs.getString(KEY_CACHED_JSON, null).orEmpty()

            val requestBuilder = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .get()

            if (cachedEtag.isNotEmpty() && cachedJson.isNotEmpty()) {
                requestBuilder.header("If-None-Match", cachedEtag)
            }

            val release = client.newCall(requestBuilder.build()).execute().use { response ->
                when {
                    response.code == 304 -> {
                        if (cachedJson.isEmpty()) {
                            throw IOException("HTTP 304 sin caché local al consultar GitHub Releases")
                        }
                        try {
                            parseLatestRelease(cachedJson)
                        } catch (e: Exception) {
                            prefs.edit().remove(KEY_ETAG).remove(KEY_CACHED_JSON).apply()
                            throw e
                        }
                    }
                    response.code == 403 || response.code == 429 -> {
                        fetchLatestReleaseViaWebFallback(response.code)
                    }
                    !response.isSuccessful -> {
                        throw IOException("HTTP ${response.code} al consultar GitHub Releases")
                    }
                    else -> {
                        val raw = response.body?.string().orEmpty()
                        val parsed = parseLatestRelease(raw)
                        val newEtag = response.header("ETag")?.trim()
                        val editor = prefs.edit().putString(KEY_CACHED_JSON, raw)
                        if (!newEtag.isNullOrEmpty()) {
                            editor.putString(KEY_ETAG, newEtag)
                        } else {
                            editor.remove(KEY_ETAG)
                        }
                        editor.apply()
                        parsed
                    }
                }
            }

            val result = if (release.versionCode > BuildConfig.VERSION_CODE) {
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(
                    latestVersionName = release.versionName,
                    latestVersionCode = release.versionCode,
                )
            }
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun openReleaseInBrowser(context: Context, releaseUrl: String) {
        val targetUrl = releaseUrl.trim().takeIf { it.startsWith("https://") }
            ?: LATEST_RELEASE_WEB_URL
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
    }

    private fun fetchLatestReleaseViaWebFallback(apiStatusCode: Int): UpdateReleaseInfo {
        val request = Request.Builder()
            .url(LATEST_RELEASE_WEB_URL)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        val tagFromRedirect = noRedirectClient.newCall(request).execute().use { response ->
            if (response.isRedirect) {
                val location = response.header("Location")?.trim().orEmpty()
                val resolvedUrl = if (location.isNotEmpty()) {
                    response.request.url.resolve(location)?.toString() ?: location
                } else {
                    ""
                }
                val match = TAG_FROM_URL_REGEX.find(resolvedUrl)
                if (match != null) {
                    Uri.decode(match.groupValues[1])
                } else {
                    null
                }
            } else if (!response.isSuccessful) {
                throw IOException(
                    "Límite de API GitHub (HTTP $apiStatusCode) y fallback HTTP ${response.code}"
                )
            } else {
                null
            }
        }

        val tagName = tagFromRedirect ?: client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(
                    "Límite de API GitHub (HTTP $apiStatusCode) y fallback HTTP ${response.code}"
                )
            }
            val finalUrl = response.request.url.toString()
            TAG_FROM_URL_REGEX.find(finalUrl)?.let { Uri.decode(it.groupValues[1]) }
                ?: throw IOException(
                    "Límite de API GitHub (HTTP $apiStatusCode) y no se pudo obtener el tag en fallback"
                )
        }

        return buildReleaseInfoFromTag(tagName, releaseUrl = null)
    }

    private fun parseLatestRelease(rawJson: String): UpdateReleaseInfo {
        val obj = Json.parseToJsonElement(rawJson).jsonObject
        val tagName = obj["tag_name"]?.jsonPrimitive?.content?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("GitHub Release sin tag_name")
        val htmlUrl = obj["html_url"]?.jsonPrimitive?.content?.trim()
            ?.takeIf { it.startsWith("https://") }

        return buildReleaseInfoFromTag(tagName, releaseUrl = htmlUrl)
    }

    private fun buildReleaseInfoFromTag(tagName: String, releaseUrl: String?): UpdateReleaseInfo {
        val cleanTag = tagName.trim()
        val versionCode = parseVersionCodeFromTag(cleanTag)
        if (versionCode <= 0) {
            throw IllegalStateException("Tag inválido en GitHub Release: $cleanTag")
        }
        val versionName = cleanTag.removePrefix("v").removePrefix("V")
        val fallbackUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/tag/$cleanTag"
        return UpdateReleaseInfo(
            versionCode = versionCode,
            versionName = versionName,
            tagName = cleanTag,
            releaseUrl = releaseUrl ?: fallbackUrl,
        )
    }
}
