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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class UpdateReleaseInfo(
    val versionCode: Int,
    val versionName: String,
    val tagName: String,
    val apkUrl: String,
    val assetName: String,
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

    private val V03_TAG_REGEX = Regex("^v?0\\.3\\.(\\d+)$", RegexOption.IGNORE_CASE)
    private val SEMVER_TAG_REGEX = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)$", RegexOption.IGNORE_CASE)

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6000L, TimeUnit.MILLISECONDS)
            .readTimeout(30000L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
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

    suspend fun checkForUpdate(): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "ha-android-widget/${BuildConfig.VERSION_NAME}")
                .header("Cache-Control", "no-cache")
                .get()
                .build()

            val body = client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} al consultar GitHub Releases")
                }
                raw
            }

            val release = parseLatestRelease(body)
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

    suspend fun downloadApk(
        context: Context,
        release: UpdateReleaseInfo,
        onProgress: (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply {
            if (!exists()) mkdirs()
        }
        updatesDir.listFiles()?.forEach { oldFile ->
            runCatching { oldFile.delete() }
        }
        val targetFile = File(updatesDir, "app-update-${release.versionCode}.apk")

        try {
            val request = Request.Builder()
                .url(release.apkUrl)
                .header("User-Agent", "ha-android-widget/${BuildConfig.VERSION_NAME}")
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
            Result.success(targetFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { targetFile.delete() }
            Result.failure(e)
        }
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

    private fun parseLatestRelease(rawJson: String): UpdateReleaseInfo {
        val obj = Json.parseToJsonElement(rawJson).jsonObject
        val tagName = obj["tag_name"]?.jsonPrimitive?.content?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("GitHub Release sin tag_name")

        val versionCode = parseVersionCodeFromTag(tagName)
        if (versionCode <= 0) {
            throw IllegalStateException("Tag inválido en GitHub Release: $tagName")
        }

        val versionName = tagName.removePrefix("v").removePrefix("V")
        val assets = obj["assets"] as? JsonArray
            ?: throw IllegalStateException("GitHub Release $tagName sin assets")

        var apkUrl = ""
        var assetName = ""
        for (element in assets) {
            val assetObj = element as? JsonObject ?: continue
            val name = assetObj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
            val url = assetObj["browser_download_url"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (name.endsWith(".apk", ignoreCase = true) && url.isNotEmpty()) {
                assetName = name
                apkUrl = url
                break
            }
        }

        if (apkUrl.isEmpty()) {
            throw IllegalStateException("Release $tagName no contiene ningún archivo .apk")
        }

        return UpdateReleaseInfo(
            versionCode = versionCode,
            versionName = versionName,
            tagName = tagName,
            apkUrl = apkUrl,
            assetName = assetName,
        )
    }
}
