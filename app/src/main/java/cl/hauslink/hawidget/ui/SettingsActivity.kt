package cl.hauslink.hawidget.ui

import android.content.ActivityNotFoundException
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cl.hauslink.hawidget.BuildConfig
import cl.hauslink.hawidget.data.AppSettings
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.SettingsStore
import cl.hauslink.hawidget.data.UpdateCheckResult
import cl.hauslink.hawidget.data.UpdateManager
import cl.hauslink.hawidget.data.UpdateReleaseInfo
import cl.hauslink.hawidget.realtime.HaRealtimeService
import cl.hauslink.hawidget.realtime.RealtimeStatus
import cl.hauslink.hawidget.realtime.ScreenStateReceiver
import cl.hauslink.hawidget.worker.HaSyncWorker
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BraunBackground = Color(0xFFE8E6E1)
private val BraunSurface = Color(0xFFF4F3EF)
private val BraunInk = Color(0xFF1C1C1A)
private val BraunMuted = Color(0xFF5C5A55)
private val BraunBorder = Color(0xFFC8C4BC)
private val BraunSuccess = Color(0xFF2E5E3E)
private val BraunError = Color(0xFF9E2A2B)
private val BraunOrange = Color(0xFFEA580C)

class SettingsActivity : ComponentActivity() {

    private lateinit var settingsStore: SettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsStore = SettingsStore(applicationContext)

        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    background = BraunBackground,
                    surface = BraunSurface,
                    primary = BraunInk,
                    onPrimary = BraunSurface,
                    onBackground = BraunInk,
                    onSurface = BraunInk,
                )
            ) {
                SettingsScreen(
                    settingsStore = settingsStore,
                    onSaved = {
                        HaSyncWorker.schedulePeriodic(this)
                        HaSyncWorker.triggerNow(this)
                        HaRealtimeService.restartIfUnlocked(this)
                        setResult(RESULT_OK)
                        finish()
                    },
                )
            }
        }
    }
}

private sealed interface ConnectionTestState {
    data object Idle : ConnectionTestState
    data object Testing : ConnectionTestState
    data class Success(val channel: String) : ConnectionTestState
    data class Error(val message: String) : ConnectionTestState
}

private sealed interface OtaUiState {
    data object Idle : OtaUiState
    data object Checking : OtaUiState
    data class UpToDate(val versionName: String, val versionCode: Int) : OtaUiState
    data class UpdateAvailable(val release: UpdateReleaseInfo) : OtaUiState
    data class Downloading(val release: UpdateReleaseInfo, val progressPercent: Int) : OtaUiState
    data class ReadyToInstall(val release: UpdateReleaseInfo, val apkFile: File) : OtaUiState
    data class Error(val message: String) : OtaUiState
}

@Composable
private fun SettingsScreen(
    settingsStore: SettingsStore,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var haLocalUrl by remember { mutableStateOf("") }
    var haExternalUrl by remember { mutableStateOf("") }
    var haToken by remember { mutableStateOf("") }
    var dashboardLocalUrl by remember { mutableStateOf("") }
    var dashboardExternalUrl by remember { mutableStateOf("") }

    var tokenVisible by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var testState by remember { mutableStateOf<ConnectionTestState>(ConnectionTestState.Idle) }
    var otaState by remember { mutableStateOf<OtaUiState>(OtaUiState.Idle) }
    var pendingInstallFile by remember { mutableStateOf<File?>(null) }

    val realtimeStatus by HaRealtimeService.statusFlow.collectAsState()
    var isBatteryUnrestricted by remember {
        mutableStateOf(HaRealtimeService.isIgnoringBatteryOptimizations(context))
    }
    var hasActiveWidgets by remember {
        mutableStateOf(ScreenStateReceiver.hasActiveWidgets(context))
    }

    val batteryOptimizationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        isBatteryUnrestricted = HaRealtimeService.isIgnoringBatteryOptimizations(context)
        hasActiveWidgets = ScreenStateReceiver.hasActiveWidgets(context)
        HaRealtimeService.restartIfUnlocked(context)
    }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val file = pendingInstallFile
        if (file != null && file.exists() && UpdateManager.canInstallPackages(context)) {
            pendingInstallFile = null
            UpdateManager.launchApkInstaller(context, file)
        }
    }

    fun currentFormSettings(): AppSettings = AppSettings(
        haLocalUrl = haLocalUrl,
        haExternalUrl = haExternalUrl,
        haToken = haToken,
        dashboardLocalUrl = dashboardLocalUrl,
        dashboardExternalUrl = dashboardExternalUrl,
    )

    fun runOtaCheck() {
        if (otaState is OtaUiState.Checking || otaState is OtaUiState.Downloading) return
        otaState = OtaUiState.Checking
        scope.launch {
            val result = UpdateManager.checkForUpdate()
            otaState = result.fold(
                onSuccess = { check ->
                    when (check) {
                        is UpdateCheckResult.UpdateAvailable -> OtaUiState.UpdateAvailable(check.release)
                        is UpdateCheckResult.UpToDate -> OtaUiState.UpToDate(
                            versionName = check.latestVersionName,
                            versionCode = check.latestVersionCode,
                        )
                    }
                },
                onFailure = { error ->
                    OtaUiState.Error(error.message ?: "Error al buscar actualizaciones")
                },
            )
        }
    }

    fun triggerInstallOrPermission(release: UpdateReleaseInfo, apkFile: File) {
        if (UpdateManager.canInstallPackages(context)) {
            UpdateManager.launchApkInstaller(context, apkFile)
        } else {
            pendingInstallFile = apkFile
            otaState = OtaUiState.ReadyToInstall(release, apkFile)
            unknownSourcesLauncher.launch(UpdateManager.createUnknownSourcesIntent(context))
        }
    }

    fun startOtaDownload(release: UpdateReleaseInfo) {
        if (otaState is OtaUiState.Downloading) return
        otaState = OtaUiState.Downloading(release, 0)
        scope.launch {
            val downloadResult = UpdateManager.downloadApk(
                context = context,
                release = release,
                onProgress = { pct ->
                    otaState = OtaUiState.Downloading(release, pct)
                },
            )
            downloadResult.fold(
                onSuccess = { file ->
                    otaState = OtaUiState.ReadyToInstall(release, file)
                    triggerInstallOrPermission(release, file)
                },
                onFailure = { error ->
                    otaState = OtaUiState.Error(error.message ?: "Error al descargar el APK")
                },
            )
        }
    }

    LaunchedEffect(Unit) {
        val loaded = settingsStore.getSettings()
        haLocalUrl = loaded.haLocalUrl
        haExternalUrl = loaded.haExternalUrl
        haToken = loaded.haToken
        dashboardLocalUrl = loaded.dashboardLocalUrl
        dashboardExternalUrl = loaded.dashboardExternalUrl
        runOtaCheck()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BraunBackground)
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "HA WIDGET",
            color = BraunMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.6.sp,
        )
        Text(
            text = "Configuración Home Assistant",
            color = BraunInk,
            fontSize = 22.sp,
            fontWeight = FontWeight.Medium,
        )

        Spacer(modifier = Modifier.height(4.dp))

        BraunInputField(
            label = "URL Local Home Assistant",
            placeholder = "http://192.168.3.245",
            value = haLocalUrl,
            onValueChange = { haLocalUrl = it },
            keyboardType = KeyboardType.Uri,
        )

        BraunInputField(
            label = "URL Externa Home Assistant",
            placeholder = "https://ha.hauslink.cl",
            value = haExternalUrl,
            onValueChange = { haExternalUrl = it },
            keyboardType = KeyboardType.Uri,
        )

        BraunInputField(
            label = "Token de Acceso (Long-Lived)",
            placeholder = "eyJhbGciOiJIUzI1NiIs...",
            value = haToken,
            onValueChange = { haToken = it },
            keyboardType = KeyboardType.Password,
            visualTransformation = if (tokenVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingContent = {
                TextButton(onClick = { tokenVisible = !tokenVisible }) {
                    Text(
                        text = if (tokenVisible) "Ocultar" else "Mostrar",
                        color = BraunInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            },
        )

        BraunInputField(
            label = "URL Local Dashboard (ha-tablet-app)",
            placeholder = "http://192.168.3.245/local/tablet/index.html",
            value = dashboardLocalUrl,
            onValueChange = { dashboardLocalUrl = it },
            keyboardType = KeyboardType.Uri,
        )

        BraunInputField(
            label = "URL Externa Dashboard (ha-tablet-app)",
            placeholder = "https://ha.hauslink.cl/local/tablet/index.html",
            value = dashboardExternalUrl,
            onValueChange = { dashboardExternalUrl = it },
            keyboardType = KeyboardType.Uri,
        )

        Spacer(modifier = Modifier.height(4.dp))

        OutlinedButton(
            onClick = {
                if (testState is ConnectionTestState.Testing) return@OutlinedButton
                testState = ConnectionTestState.Testing
                val snapshot = currentFormSettings()
                scope.launch {
                    val client = HaApiClient { snapshot }
                    val result = client.checkConnection()
                    testState = result.fold(
                        onSuccess = { channel -> ConnectionTestState.Success(channel) },
                        onFailure = { error ->
                            ConnectionTestState.Error(
                                error.message ?: "Error desconocido al conectar con Home Assistant"
                            )
                        },
                    )
                }
            },
            enabled = testState !is ConnectionTestState.Testing && !isSaving,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, BraunInk),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = BraunSurface,
                contentColor = BraunInk,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            if (testState is ConnectionTestState.Testing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = BraunInk,
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = "Probando conexión...",
                        fontWeight = FontWeight.Medium,
                    )
                }
            } else {
                Text(
                    text = "Probar conexión HA",
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        when (val state = testState) {
            ConnectionTestState.Idle, ConnectionTestState.Testing -> Unit
            is ConnectionTestState.Success -> {
                StatusBanner(
                    text = "Conectado vía ${state.channel}",
                    accentColor = BraunSuccess,
                )
            }
            is ConnectionTestState.Error -> {
                StatusBanner(
                    text = "Error: ${state.message}",
                    accentColor = BraunError,
                )
            }
        }

        Button(
            onClick = {
                if (isSaving) return@Button
                isSaving = true
                val snapshot = currentFormSettings()
                scope.launch {
                    settingsStore.saveSettings(snapshot)
                    isSaving = false
                    onSaved()
                }
            },
            enabled = !isSaving,
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = BraunInk,
                contentColor = BraunSurface,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            Text(
                text = if (isSaving) "Guardando..." else "Guardar",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        RealtimeStatusSection(
            status = realtimeStatus,
            isBatteryUnrestricted = isBatteryUnrestricted,
            hasActiveWidgets = hasActiveWidgets,
            onRequestBatteryUnrestricted = {
                try {
                    batteryOptimizationLauncher.launch(
                        HaRealtimeService.createBatteryOptimizationIntent(context)
                    )
                } catch (_: ActivityNotFoundException) {
                    runCatching {
                        batteryOptimizationLauncher.launch(
                            HaRealtimeService.createBatterySettingsFallbackIntent()
                        )
                    }
                }
            },
            onReconnectClick = {
                isBatteryUnrestricted = HaRealtimeService.isIgnoringBatteryOptimizations(context)
                hasActiveWidgets = ScreenStateReceiver.hasActiveWidgets(context)
                HaRealtimeService.restartIfUnlocked(context)
            },
        )

        OtaUpdateSection(
            otaState = otaState,
            onCheckClick = { runOtaCheck() },
            onDownloadInstallClick = { release -> startOtaDownload(release) },
            onInstallExistingClick = { release, file -> triggerInstallOrPermission(release, file) },
        )
    }
}

@Composable
private fun RealtimeStatusSection(
    status: RealtimeStatus,
    isBatteryUnrestricted: Boolean,
    hasActiveWidgets: Boolean,
    onRequestBatteryUnrestricted: () -> Unit,
    onReconnectClick: () -> Unit,
) {
    val accentColor = when (status.state) {
        "Conectado" -> BraunSuccess
        "Error" -> BraunError
        "Conectando...", "Reconectando...", "Bloqueado en segundo plano" -> BraunOrange
        else -> BraunMuted
    }
    val timeLabel = if (status.lastEventAtMs > 0L) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(status.lastEventAtMs))
    } else {
        null
    }
    val statusText = buildString {
        append("Estado: ${status.state}")
        if (!status.channel.isNullOrBlank()) {
            append(" (${status.channel})")
        }
        if (timeLabel != null) {
            append(" · último dato $timeLabel")
        }
        if (!status.detail.isNullOrBlank()) {
            append("\n${status.detail}")
        }
    }

    Surface(
        color = BraunSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, BraunBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "TIEMPO REAL (WEBSOCKET)",
                color = BraunMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.4.sp,
            )
            StatusBanner(
                text = statusText,
                accentColor = accentColor,
            )
            if (!hasActiveWidgets) {
                Text(
                    text = "Agrega el widget a la pantalla de inicio para activar el servicio en tiempo real.",
                    color = BraunMuted,
                    fontSize = 12.sp,
                )
            }
            Text(
                text = if (isBatteryUnrestricted) {
                    "Batería: Sin restricciones (WebSocket habilitado al desbloquear)"
                } else {
                    "Batería: Optimizada (Android 12+ puede bloquear el WebSocket al desbloquear)"
                },
                color = if (isBatteryUnrestricted) BraunSuccess else BraunOrange,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!isBatteryUnrestricted) {
                Button(
                    onClick = onRequestBatteryUnrestricted,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BraunOrange,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Text(
                        text = "Activar batería sin restricciones",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            OutlinedButton(
                onClick = onReconnectClick,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, BraunInk),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = BraunSurface,
                    contentColor = BraunInk,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                Text(
                    text = "Reconectar WebSocket ahora",
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun OtaUpdateSection(
    otaState: OtaUiState,
    onCheckClick: () -> Unit,
    onDownloadInstallClick: (UpdateReleaseInfo) -> Unit,
    onInstallExistingClick: (UpdateReleaseInfo, File) -> Unit,
) {
    Surface(
        color = BraunSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, BraunBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "ACTUALIZACIONES (OTA)",
                color = BraunMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.4.sp,
            )
            Text(
                text = "Versión instalada: v${BuildConfig.VERSION_NAME} (código ${BuildConfig.VERSION_CODE})",
                color = BraunInk,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Origen: GitHub Releases (latest)",
                color = BraunMuted,
                fontSize = 12.sp,
            )

            OutlinedButton(
                onClick = onCheckClick,
                enabled = otaState !is OtaUiState.Checking && otaState !is OtaUiState.Downloading,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, BraunInk),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = BraunSurface,
                    contentColor = BraunInk,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                if (otaState is OtaUiState.Checking) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = BraunInk,
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = "Buscando actualización...",
                            fontWeight = FontWeight.Medium,
                        )
                    }
                } else {
                    Text(
                        text = "Buscar actualización",
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            when (otaState) {
                OtaUiState.Idle, OtaUiState.Checking -> Unit
                is OtaUiState.UpToDate -> {
                    StatusBanner(
                        text = "App actualizada (última: v${otaState.versionName} · código ${otaState.versionCode})",
                        accentColor = BraunSuccess,
                    )
                }
                is OtaUiState.UpdateAvailable -> {
                    StatusBanner(
                        text = "Nueva versión disponible: v${otaState.release.versionName} (código ${otaState.release.versionCode})",
                        accentColor = BraunOrange,
                    )
                    Button(
                        onClick = { onDownloadInstallClick(otaState.release) },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BraunOrange,
                            contentColor = Color.White,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Text(
                            text = "Descargar e instalar",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                is OtaUiState.Downloading -> {
                    val pctLabel = if (otaState.progressPercent >= 0) {
                        "Descargando v${otaState.release.versionName}... ${otaState.progressPercent}%"
                    } else {
                        "Descargando v${otaState.release.versionName}..."
                    }
                    Text(
                        text = pctLabel,
                        color = BraunInk,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (otaState.progressPercent >= 0) {
                        LinearProgressIndicator(
                            progress = { otaState.progressPercent / 100f },
                            color = BraunOrange,
                            trackColor = BraunBorder,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(
                            color = BraunOrange,
                            trackColor = BraunBorder,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                is OtaUiState.ReadyToInstall -> {
                    StatusBanner(
                        text = "APK descargado (v${otaState.release.versionName}). Otorga el permiso de instalación si se solicita.",
                        accentColor = BraunSuccess,
                    )
                    Button(
                        onClick = { onInstallExistingClick(otaState.release, otaState.apkFile) },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BraunInk,
                            contentColor = BraunSurface,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Text(
                            text = "Instalar APK",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                is OtaUiState.Error -> {
                    StatusBanner(
                        text = otaState.message,
                        accentColor = BraunError,
                    )
                }
            }
        }
    }
}

@Composable
private fun BraunInputField(
    label: String,
    placeholder: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            color = BraunInk,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = {
                Text(
                    text = placeholder,
                    color = BraunMuted.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                )
            },
            singleLine = true,
            visualTransformation = visualTransformation,
            trailingIcon = trailingContent,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                autoCorrectEnabled = false,
            ),
            shape = RoundedCornerShape(8.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = BraunSurface,
                unfocusedContainerColor = BraunSurface,
                focusedTextColor = BraunInk,
                unfocusedTextColor = BraunInk,
                focusedBorderColor = BraunInk,
                unfocusedBorderColor = BraunBorder,
                cursorColor = BraunInk,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun StatusBanner(
    text: String,
    accentColor: Color,
) {
    Surface(
        color = BraunSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, accentColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            color = accentColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}
