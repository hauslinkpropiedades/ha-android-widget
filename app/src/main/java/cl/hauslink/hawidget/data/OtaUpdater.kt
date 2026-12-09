package cl.hauslink.hawidget.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import cl.hauslink.hawidget.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class OtaReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
)

sealed interface OtaCheckResult {
    data class UpdateAvailable(val release: OtaReleaseInfo) : OtaCheckResult
    data class UpToDate(val latestVersionName: String, val latestVersionCode: Int) : OtaCheckResult
}

object OtaUpdater {

    const val MANIFEST_PATH = "/local/android-widget/version.json"
    const val APK_PATH = "/local/android-widget/app-latest.apk"
    const val DEFAULT_BASE_URL = SettingsStore.DEFAULT_HA_LOCAL_URL

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4000L, TimeUnit.MILLISECONDS)
            .readTimeout(20000L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun checkForUpdate(settings: AppSettings): Result<OtaCheckResult> =
        withContext(Dispatchers.IO) {
            val candidateUrls = buildCandidateUrls(settings, MANIFEST_PATH)
            var lastError: Exception? = null

            for (url in candidateUrls) {
                try {
                    val request = Request.Builder()
                        .url(url)
                        .header("Accept", "application/json")
                        .header("Cache-Control", "no-cache")
                        .get()
                        .build()

                    val body = client.newCall(request).execute().use { response ->
                        val raw = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            throw IOException("HTTP ${response.code} al consultar $url")
                        }
                        raw
                    }

                    val release = parseManifest(body, baseUrlFromManifestUrl(url))
                    val result = if (release.versionCode > BuildConfig.VERSION_CODE) {
                        OtaCheckResult.UpdateAvailable(release)
                    } else {
                        OtaCheckResult.UpToDate(
                            latestVersionName = release.versionName,
                            latestVersionCode = release.versionCode,
                        )
                    }
                    return@withContext Result.success(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
            }

            Result.failure(
                lastError ?: IllegalStateException("No se pudo comprobar actualizaciones OTA.")
            )
        }

    suspend fun downloadApk(
        context: Context,
        release: OtaReleaseInfo,
        settings: AppSettings,
        onProgress: (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val candidateApkUrls = buildList {
            val primary = release.apkUrl.trim()
            if (primary.isNotEmpty()) add(primary)
            buildCandidateUrls(settings, APK_PATH).forEach { fallback ->
                if (fallback !in this) add(fallback)
            }
        }

        val updatesDir = File(context.cacheDir, "updates").apply {
            if (!exists()) mkdirs()
        }
        updatesDir.listFiles()?.forEach { oldFile ->
            runCatching { oldFile.delete() }
        }
        val targetFile = File(updatesDir, "app-update-${release.versionCode}.apk")
        var lastError: Exception? = null

        for (apkUrl in candidateApkUrls) {
            try {
                val request = Request.Builder()
                    .url(apkUrl)
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} al descargar APK")
                    }
                    val body = response.body ?: throw IOException("Respuesta vacía al descargar APK")
                    val totalBytes = body.contentLength()
                    var downloadedBytes = 0L
                    var lastReportedPct = -1

                    withContext(Dispatchers.Main) {
                        onProgress(if (totalBytes > 0L) 0 else -1)
                    }

                    body.byteStream().use { input ->
                        FileOutputStream(targetFile).use { output ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                if (totalBytes > 0L) {
                                    val pct = ((downloadedBytes * 100L) / totalBytes)
                                        .toInt()
                                        .coerceIn(0, 100)
                                    if (pct != lastReportedPct) {
                                        lastReportedPct = pct
                                        withContext(Dispatchers.Main) {
                                            onProgress(pct)
                                        }
                                    }
                                }
                            }
                            output.flush()
                        }
                    }
                }

                if (!targetFile.exists() || targetFile.length() == 0L) {
                    throw IOException("El APK descargado está vacío.")
                }

                withContext(Dispatchers.Main) {
                    onProgress(100)
                }
                return@withContext Result.success(targetFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { targetFile.delete() }
                lastError = e
            }
        }

        Result.failure(
            lastError ?: IOException("No se pudo descargar el APK de actualización.")
        )
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownSourcesIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun buildCandidateUrls(settings: AppSettings, path: String): List<String> {
        val localBase = settings.haLocalUrl.trim().trimEnd('/').ifEmpty { DEFAULT_BASE_URL }
        val externalBase = settings.haExternalUrl.trim().trimEnd('/')
        return buildList {
            add("$localBase$path")
            if (externalBase.isNotEmpty() && externalBase != localBase) {
                add("$externalBase$path")
            }
        }
    }

    private fun baseUrlFromManifestUrl(manifestUrl: String): String {
        return manifestUrl.removeSuffix(MANIFEST_PATH).trimEnd('/')
    }

    private fun parseManifest(rawJson: String, fallbackBaseUrl: String): OtaReleaseInfo {
        val obj = Json.parseToJsonElement(rawJson).jsonObject
        val versionCode = obj["versionCode"]?.jsonPrimitive?.intOrNull
            ?: obj["versionCode"]?.jsonPrimitive?.content?.toIntOrNull()
            ?: throw IllegalStateException("version.json sin versionCode válido")
        val versionName = obj["versionName"]?.jsonPrimitive?.content?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: versionCode.toString()
        val rawApkUrl = obj["apkUrl"]?.jsonPrimitive?.content?.trim().orEmpty()
        val resolvedApkUrl = when {
            rawApkUrl.startsWith("http://") || rawApkUrl.startsWith("https://") -> rawApkUrl
            rawApkUrl.startsWith("/") -> "$fallbackBaseUrl$rawApkUrl"
            rawApkUrl.isNotEmpty() -> "$fallbackBaseUrl/$rawApkUrl"
            else -> "$fallbackBaseUrl$APK_PATH"
        }
        return OtaReleaseInfo(
            versionCode = versionCode,
            versionName = versionName,
            apkUrl = resolvedApkUrl,
        )
    }
}
