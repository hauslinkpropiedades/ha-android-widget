package cl.hauslink.hawidget.ui

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import cl.hauslink.hawidget.data.AppSettings
import cl.hauslink.hawidget.data.CameraEntityConfig
import cl.hauslink.hawidget.data.EntityState
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private val CamBackground = Color(0xFFE8E6E1)
private val CamSurface = Color(0xFFF4F3EF)
private val CamInset = Color(0xFFE5E3DD)
private val CamInk = Color(0xFF1C1C1A)
private val CamMuted = Color(0xFF6E6D68)
private val CamBorder = Color(0xFFC8C4BC)
private val CamLiveRed = Color(0xFFDC2626)

class CamerasActivity : ComponentActivity() {

    private lateinit var settingsStore: SettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsStore = SettingsStore(applicationContext)

        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    background = CamBackground,
                    surface = CamSurface,
                    primary = CamInk,
                    onPrimary = CamSurface,
                    onBackground = CamInk,
                    onSurface = CamInk,
                )
            ) {
                CamerasScreen(
                    settingsStore = settingsStore,
                    onBack = { finish() },
                    onOpenSettings = {
                        startActivity(Intent(this, SettingsActivity::class.java))
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    companion object {
        const val ACTION_OPEN_CAMERAS = "cl.hauslink.hawidget.ACTION_OPEN_CAMERAS"
        const val EXTRA_OPEN_CAMERAS = "OPEN_CAMERAS"
        const val REQUEST_CODE_OPEN_CAMERAS = 4102

        fun createLaunchIntent(context: Context): Intent {
            return Intent(context.applicationContext, CamerasActivity::class.java).apply {
                action = ACTION_OPEN_CAMERAS
                data = Uri.parse("hawidget://cameras/open")
                putExtra(EXTRA_OPEN_CAMERAS, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }

        fun createWidgetPendingIntent(context: Context): PendingIntent {
            return PendingIntent.getActivity(
                context.applicationContext,
                REQUEST_CODE_OPEN_CAMERAS,
                createLaunchIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}

private enum class StreamQuality { SD, HD }

@Composable
private fun CamerasScreen(
    settingsStore: SettingsStore,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snapshotClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(3500L, TimeUnit.MILLISECONDS)
            .readTimeout(6000L, TimeUnit.MILLISECONDS)
            .build()
    }

    var settings by remember { mutableStateOf<AppSettings?>(null) }
    var states by remember { mutableStateOf<Map<String, EntityState>>(emptyMap()) }
    var activeBaseUrl by remember { mutableStateOf("") }
    var activeChannel by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var selectedCameraId by remember { mutableStateOf<String?>(null) }
    var quality by remember { mutableStateOf(StreamQuality.HD) }
    var refreshTrigger by remember { mutableIntStateOf(0) }
    var ptzBusyDir by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refreshTrigger) {
        isLoading = true
        errorMessage = null
        val loaded = settingsStore.getSettings()
        settings = loaded
        if (loaded.haToken.isBlank() || !loaded.hasHaUrl) {
            isLoading = false
            errorMessage = "Configura la URL y token de Home Assistant en Ajustes."
            return@LaunchedEffect
        }

        val client = HaApiClient { loaded }
        val result = client.getStates()
        result.fold(
            onSuccess = { list ->
                val map = list.associateBy { it.entityId }
                states = map
                val channel = client.lastChannel ?: HaApiClient.CHANNEL_LOCAL
                activeChannel = channel
                activeBaseUrl = if (channel == HaApiClient.CHANNEL_EXTERNAL && loaded.haExternalUrl.isNotBlank()) {
                    loaded.haExternalUrl.trim().trimEnd('/')
                } else {
                    loaded.haLocalUrl.trim().trimEnd('/').ifEmpty {
                        loaded.haExternalUrl.trim().trimEnd('/')
                    }
                }
                isLoading = false
            },
            onFailure = { error ->
                isLoading = false
                errorMessage = error.message ?: "Error al conectar con Home Assistant"
            },
        )
    }

    fun resolveThumbId(cam: CameraEntityConfig): String {
        val thumb = states[cam.thumbId]
        if (thumb != null && thumb.state != "unavailable" && thumb.state != "unknown") {
            return cam.thumbId
        }
        val hd = states[cam.hdId]
        if (hd != null && hd.state != "unavailable" && hd.state != "unknown") {
            return cam.hdId
        }
        return cam.id
    }

    fun isEntityOnline(entityId: String): Boolean {
        val ent = states[entityId] ?: return false
        val st = ent.state.lowercase()
        return st.isNotBlank() && st != "unavailable" && st != "unknown"
    }

    val liveCount = HaEntitiesConfig.CAMERAS.count { isEntityOnline(resolveThumbId(it)) }
    val selectedCamera = selectedCameraId?.let { id ->
        HaEntitiesConfig.CAMERAS.firstOrNull { it.id == id }
    }

    fun sendPtzCommand(dir: String, entityId: String?) {
        val currentSettings = settings ?: return
        if (entityId.isNullOrBlank()) return
        ptzBusyDir = dir
        scope.launch {
            val client = HaApiClient { currentSettings }
            val payload = buildJsonObject { put("entity_id", entityId) }.toString()
            client.callService("button", "press", payload)
            delay(250L)
            if (ptzBusyDir == dir) {
                ptzBusyDir = null
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CamBackground)
            .systemBarsPadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onBack,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, CamBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = CamSurface,
                    contentColor = CamInk,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp),
            ) {
                Text("Atrás", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Cámaras",
                    color = CamInk,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (liveCount > 0) CamLiveRed else CamMuted),
                    )
                    Text(
                        text = buildString {
                            append("$liveCount en vivo")
                            if (activeChannel.isNotBlank()) append(" · $activeChannel")
                        },
                        color = CamMuted,
                        fontSize = 11.sp,
                    )
                }
            }

            OutlinedButton(
                onClick = { refreshTrigger++ },
                enabled = !isLoading,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, CamBorder),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = CamSurface,
                    contentColor = CamInk,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp),
            ) {
                Text("Refrescar", fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Camera selector chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CameraChip(
                label = "Todas",
                selected = selectedCamera == null,
                onClick = { selectedCameraId = null },
            )
            HaEntitiesConfig.CAMERAS.forEach { cam ->
                CameraChip(
                    label = cam.name,
                    selected = selectedCamera?.id == cam.id,
                    onClick = {
                        selectedCameraId = cam.id
                        quality = if (isEntityOnline(cam.hdId)) StreamQuality.HD else StreamQuality.SD
                    },
                )
            }
        }

        when {
            isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = CamInk)
                }
            }

            errorMessage != null -> {
                Surface(
                    color = CamSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CamBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = errorMessage.orEmpty(),
                            color = CamInk,
                            fontSize = 14.sp,
                        )
                        Button(
                            onClick = onOpenSettings,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CamInk,
                                contentColor = CamSurface,
                            ),
                        ) {
                            Text("Abrir Ajustes")
                        }
                    }
                }
            }

            selectedCamera != null -> {
                val activeStreamEntityId = when {
                    quality == StreamQuality.HD && isEntityOnline(selectedCamera.hdId) -> selectedCamera.hdId
                    isEntityOnline(selectedCamera.sdId) -> selectedCamera.sdId
                    else -> resolveThumbId(selectedCamera)
                }
                val streamEntity = states[activeStreamEntityId]
                val streamOnline = isEntityOnline(activeStreamEntityId)
                val haToken = settings?.haToken.orEmpty()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Quality & back-to-grid controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${selectedCamera.name} · ${quality.name}",
                            color = CamInk,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CameraChip(
                                label = "SD",
                                selected = quality == StreamQuality.SD,
                                enabled = isEntityOnline(selectedCamera.sdId),
                                onClick = { quality = StreamQuality.SD },
                            )
                            CameraChip(
                                label = "HD",
                                selected = quality == StreamQuality.HD,
                                enabled = isEntityOnline(selectedCamera.hdId),
                                onClick = { quality = StreamQuality.HD },
                            )
                        }
                    }

                    Surface(
                        color = CamInk,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, CamBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 10f),
                    ) {
                        if (streamOnline && activeBaseUrl.isNotBlank()) {
                            LiveStreamWebView(
                                baseUrl = activeBaseUrl,
                                entityId = activeStreamEntityId,
                                accessToken = streamEntity?.attributes?.get("access_token"),
                                haBearerToken = haToken,
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Sin señal (${selectedCamera.name})",
                                    color = CamSurface,
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }

                    val ptz = selectedCamera.ptz
                    val hasPtz = ptz != null && (
                        states.containsKey(ptz.up) ||
                            states.containsKey(ptz.down) ||
                            states.containsKey(ptz.left) ||
                            states.containsKey(ptz.right)
                        )
                    if (hasPtz && ptz != null) {
                        Surface(
                            color = CamSurface,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, CamBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "CONTROL PTZ",
                                    color = CamMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.2.sp,
                                )
                                PtzButton(
                                    label = "↑",
                                    active = ptzBusyDir == "up",
                                    onClick = { sendPtzCommand("up", ptz.up) },
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PtzButton(
                                        label = "←",
                                        active = ptzBusyDir == "left",
                                        onClick = { sendPtzCommand("left", ptz.left) },
                                    )
                                    Text(
                                        text = "PTZ",
                                        color = CamMuted,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    PtzButton(
                                        label = "→",
                                        active = ptzBusyDir == "right",
                                        onClick = { sendPtzCommand("right", ptz.right) },
                                    )
                                }
                                PtzButton(
                                    label = "↓",
                                    active = ptzBusyDir == "down",
                                    onClick = { sendPtzCommand("down", ptz.down) },
                                )
                            }
                        }
                    }
                }
            }

            else -> {
                // 2x2 Grid of all 4 cameras
                val cameraRows = HaEntitiesConfig.CAMERAS.chunked(2)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    cameraRows.forEach { pair ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { cam ->
                                val thumbId = resolveThumbId(cam)
                                val entity = states[thumbId]
                                val online = isEntityOnline(thumbId)
                                CameraGridTile(
                                    camera = cam,
                                    entityId = thumbId,
                                    entity = entity,
                                    online = online,
                                    baseUrl = activeBaseUrl,
                                    haToken = settings?.haToken.orEmpty(),
                                    httpClient = snapshotClient,
                                    onClick = {
                                        selectedCameraId = cam.id
                                        quality = if (isEntityOnline(cam.hdId)) {
                                            StreamQuality.HD
                                        } else {
                                            StreamQuality.SD
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxSize(),
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) CamInk else CamInset,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (selected) CamInk else CamBorder),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> CamMuted.copy(alpha = 0.45f)
                selected -> CamSurface
                else -> CamInk
            },
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun CameraGridTile(
    camera: CameraEntityConfig,
    entityId: String,
    entity: EntityState?,
    online: Boolean,
    baseUrl: String,
    haToken: String,
    httpClient: OkHttpClient,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var frameBitmap by remember(entityId, baseUrl) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(entityId, baseUrl, online, haToken) {
        if (!online || baseUrl.isBlank()) {
            frameBitmap = null
            return@LaunchedEffect
        }
        val accessToken = entity?.attributes?.get("access_token")
        while (isActive) {
            val loadedBitmap = withContext(Dispatchers.IO) {
                fetchCameraSnapshot(
                    client = httpClient,
                    baseUrl = baseUrl,
                    entityId = entityId,
                    accessToken = accessToken,
                    haBearerToken = haToken,
                )
            }
            if (loadedBitmap != null) {
                frameBitmap = loadedBitmap
            }
            delay(1300L)
        }
    }

    Surface(
        color = CamInset,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, CamBorder),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val bmp = frameBitmap
            when {
                !online -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Sin señal",
                            color = CamMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                bmp != null -> {
                    Image(
                        bitmap = bmp,
                        contentDescription = camera.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                else -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = CamInk,
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }

            if (online) {
                Surface(
                    color = CamInk.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(CamLiveRed),
                        )
                        Text(
                            text = "LIVE",
                            color = CamSurface,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Surface(
                color = CamInk.copy(alpha = 0.85f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
            ) {
                Text(
                    text = camera.name,
                    color = CamSurface,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LiveStreamWebView(
    baseUrl: String,
    entityId: String,
    accessToken: String?,
    haBearerToken: String,
) {
    val tokenQuery = accessToken?.takeIf { it.isNotBlank() }?.let {
        "?token=${URLEncoder.encode(it, "UTF-8")}"
    }.orEmpty()
    val streamUrl = "$baseUrl/api/camera_proxy_stream/$entityId$tokenQuery"
    val snapshotBaseUrl = "$baseUrl/api/camera_proxy/$entityId$tokenQuery"
    val sep = if (tokenQuery.isNotEmpty()) "&" else "?"

    val html = """
        <!DOCTYPE html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0" />
          <style>
            html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: #1C1C1A; display: flex; align-items: center; justify-content: center; overflow: hidden; }
            img { width: 100%; height: 100%; object-fit: contain; }
          </style>
        </head>
        <body>
          <img id="cam" src="$streamUrl" />
          <script>
            const img = document.getElementById('cam');
            let polling = false;
            img.onerror = function () {
              if (polling) return;
              polling = true;
              const refresh = () => {
                img.src = '$snapshotBaseUrl${sep}t=' + Date.now();
              };
              refresh();
              setInterval(refresh, 1000);
            };
          </script>
        </body>
        </html>
    """.trimIndent()

    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(android.graphics.Color.parseColor("#1C1C1A"))
                settings.apply {
                    javaScriptEnabled = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                webViewClient = WebViewClient()
                webViewRef = this
            }
        },
        update = { wv ->
            if (wv.tag != streamUrl) {
                wv.tag = streamUrl
                wv.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun PtzButton(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (active) CamInk else CamInset,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (active) CamInk else CamBorder),
        modifier = Modifier
            .size(width = 52.dp, height = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                color = if (active) CamSurface else CamInk,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private fun fetchCameraSnapshot(
    client: OkHttpClient,
    baseUrl: String,
    entityId: String,
    accessToken: String?,
    haBearerToken: String,
): ImageBitmap? {
    val tokenParam = accessToken?.takeIf { it.isNotBlank() }?.let {
        "?token=${URLEncoder.encode(it, "UTF-8")}&t=${System.currentTimeMillis()}"
    } ?: "?t=${System.currentTimeMillis()}"

    val requestBuilder = Request.Builder()
        .url("$baseUrl/api/camera_proxy/$entityId$tokenParam")
        .header("Cache-Control", "no-cache")
        .get()

    if (haBearerToken.isNotBlank()) {
        requestBuilder.header("Authorization", "Bearer $haBearerToken")
    }

    return try {
        client.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) return null
            val bytes = response.body?.bytes() ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }
    } catch (_: Exception) {
        null
    }
}
