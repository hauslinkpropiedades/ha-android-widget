package cl.hauslink.hawidget.realtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.updateAll
import cl.hauslink.hawidget.data.EntityState
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.SettingsStore
import cl.hauslink.hawidget.data.WidgetStateStore
import cl.hauslink.hawidget.widget.HaDashboardWidget
import cl.hauslink.hawidget.worker.HaSyncWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class RealtimeStatus(
    val state: String = "Detenido",
    val channel: String? = null,
    val detail: String? = null,
    val lastEventAtMs: Long = 0L,
)

class HaRealtimeService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.IO)

    private lateinit var settingsStore: SettingsStore
    private lateinit var widgetStateStore: WidgetStateStore

    private val baseClient: OkHttpClient by lazy { OkHttpClient.Builder().build() }
    private val localWsClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(LOCAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(LOCAL_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
            .build()
    }
    private val externalWsClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(EXTERNAL_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(EXTERNAL_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    private val connectionGeneration = AtomicLong(0L)
    private val messageIdCounter = AtomicInteger(1)
    private val updatesMutex = Mutex()
    private val pendingUpdates = linkedMapOf<String, EntityState>()
    private val dashboardWidget = HaDashboardWidget()

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var isAuthenticated: Boolean = false

    @Volatile
    private var isShuttingDown: Boolean = false

    @Volatile
    private var activeChannel: String = HaApiClient.CHANNEL_LOCAL

    @Volatile
    private var pendingGetStatesId: Int = -1

    @Volatile
    private var pendingPingId: Int = -1

    @Volatile
    private var backoffIndex: Int = 0

    private val lastGetStatesSentAtMs = AtomicLong(0L)
    private val lastInboundMessageAtMs = AtomicLong(0L)
    private val lastStateEventAtMs = AtomicLong(0L)
    private val lastWidgetFlushAtMs = AtomicLong(0L)
    private val pingSentAtMs = AtomicLong(0L)

    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var throttleJob: Job? = null
    private var handshakeTimeoutJob: Job? = null
    private var watchdogJob: Job? = null

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered: Boolean = false
    private var initialNetworkObserved: Boolean = false

    @Volatile
    private var lastNetworkHandle: Long = -1L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val handle = network.networkHandle
            if (!initialNetworkObserved) {
                initialNetworkObserved = true
                lastNetworkHandle = handle
                return
            }
            if (handle == lastNetworkHandle) return
            lastNetworkHandle = handle

            if (isShuttingDown ||
                !ScreenStateReceiver.isScreenUnlocked(applicationContext) ||
                !ScreenStateReceiver.hasActiveWidgets(applicationContext)
            ) {
                return
            }

            serviceScope.launch {
                connectionGeneration.incrementAndGet()
                connectJob?.cancel()
                reconnectJob?.cancel()
                handshakeTimeoutJob?.cancel()
                watchdogJob?.cancel()
                isAuthenticated = false
                pendingGetStatesId = -1
                pendingPingId = -1
                backoffIndex = 0
                runCatching { activeWebSocket?.close(1000, "Network changed") }
                activeWebSocket = null
                connectFromStart()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(applicationContext)
        widgetStateStore = WidgetStateStore(applicationContext)
        ensureNotificationChannel()
        ensureForeground()
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        ScreenStateReceiver.register(applicationContext)

        if (intent?.action == ACTION_STOP ||
            !ScreenStateReceiver.isScreenUnlocked(this) ||
            !ScreenStateReceiver.hasActiveWidgets(this)
        ) {
            shutdownAndStop()
            return START_NOT_STICKY
        }

        isShuttingDown = false
        val action = intent?.action
        val ws = activeWebSocket

        if (action == ACTION_RESTART) {
            connectionGeneration.incrementAndGet()
            connectJob?.cancel()
            reconnectJob?.cancel()
            handshakeTimeoutJob?.cancel()
            watchdogJob?.cancel()
            isAuthenticated = false
            pendingGetStatesId = -1
            pendingPingId = -1
            runCatching { ws?.close(1000, "Restarting with updated settings") }
            activeWebSocket = null
            backoffIndex = 0
            connectFromStart()
            return START_NOT_STICKY
        }

        if (ws != null && isAuthenticated) {
            if (action == ACTION_START_AND_SYNC) {
                sendGetStates(ws)
                if (pendingPingId == -1) {
                    sendHaPing(ws)
                }
            }
            return START_NOT_STICKY
        }

        if (ws == null && connectJob?.isActive != true && reconnectJob?.isActive != true) {
            backoffIndex = 0
            connectFromStart()
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        shutdownAndStop()
    }

    override fun onDestroy() {
        isShuttingDown = true
        unregisterNetworkCallback()
        connectionGeneration.incrementAndGet()
        connectJob?.cancel()
        reconnectJob?.cancel()
        handshakeTimeoutJob?.cancel()
        watchdogJob?.cancel()
        throttleJob?.cancel()
        pendingPingId = -1
        runCatching { activeWebSocket?.close(1000, "Service destroyed") }
        activeWebSocket = null
        serviceScope.cancel()
        if (_statusFlow.value.state != "Error") {
            _statusFlow.value = RealtimeStatus(
                state = "Detenido",
                detail = "Pantalla apagada o servicio detenido",
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Monitor Home Assistant",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Actualización en tiempo real del widget mientras la pantalla está desbloqueada"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle("Monitor Home Assistant activo")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun ensureForeground() {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), fgsType)
        }
    }

    private fun connectFromStart() {
        connectJob?.cancel()
        connectJob = serviceScope.launch {
            val settings = try {
                settingsStore.getSettings()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                shutdownAndStop()
                return@launch
            }

            val token = settings.haToken.trim()
            if (token.isEmpty()) {
                _statusFlow.value = RealtimeStatus(
                    state = "Detenido",
                    detail = "Falta token de Home Assistant",
                )
                shutdownAndStop()
                return@launch
            }

            val candidates = buildEndpointCandidates(
                localUrl = settings.haLocalUrl,
                externalUrl = settings.haExternalUrl,
            )
            if (candidates.isEmpty()) {
                _statusFlow.value = RealtimeStatus(
                    state = "Detenido",
                    detail = "Sin URL local ni externa configurada",
                )
                shutdownAndStop()
                return@launch
            }

            openCandidate(candidates, index = 0, token = token)
        }
    }

    private fun openCandidate(
        candidates: List<EndpointCandidate>,
        index: Int,
        token: String,
    ) {
        if (isShuttingDown ||
            !ScreenStateReceiver.isScreenUnlocked(applicationContext) ||
            !ScreenStateReceiver.hasActiveWidgets(applicationContext)
        ) {
            shutdownAndStop()
            return
        }

        val candidate = candidates.getOrNull(index)
        if (candidate == null) {
            scheduleReconnect(candidates, token)
            return
        }

        val gen = connectionGeneration.incrementAndGet()
        handshakeTimeoutJob?.cancel()
        watchdogJob?.cancel()
        isAuthenticated = false
        pendingGetStatesId = -1
        pendingPingId = -1
        activeChannel = candidate.channel
        _statusFlow.value = RealtimeStatus(
            state = "Conectando...",
            channel = candidate.channel,
            detail = candidate.wsUrl,
        )
        runCatching { activeWebSocket?.close(1000, "Switching endpoint") }
        activeWebSocket = null

        val client = if (candidate.isLocal) localWsClient else externalWsClient
        val request = Request.Builder()
            .url(candidate.wsUrl)
            .build()

        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (isShuttingDown || gen != connectionGeneration.get()) return
                    lastInboundMessageAtMs.set(SystemClock.elapsedRealtime())
                    handleIncomingMessage(
                        webSocket = webSocket,
                        rawText = text,
                        token = token,
                        channel = candidate.channel,
                        candidates = candidates,
                    )
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (gen != connectionGeneration.get()) return
                    handshakeTimeoutJob?.cancel()
                    watchdogJob?.cancel()
                    pendingPingId = -1
                    handleSocketDisconnect(
                        candidates = candidates,
                        failedIndex = index,
                        token = token,
                    )
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (gen != connectionGeneration.get()) return
                    handshakeTimeoutJob?.cancel()
                    watchdogJob?.cancel()
                    pendingPingId = -1
                    handleSocketDisconnect(
                        candidates = candidates,
                        failedIndex = index,
                        token = token,
                    )
                }
            },
        )
        activeWebSocket = ws

        val handshakeTimeoutMs = if (candidate.isLocal) {
            LOCAL_HANDSHAKE_TIMEOUT_MS
        } else {
            EXTERNAL_HANDSHAKE_TIMEOUT_MS
        }
        handshakeTimeoutJob = serviceScope.launch {
            delay(handshakeTimeoutMs)
            if (isShuttingDown || gen != connectionGeneration.get() || isAuthenticated) {
                return@launch
            }
            connectionGeneration.incrementAndGet()
            runCatching { ws.close(1001, "Handshake timeout") }
            runCatching { ws.cancel() }
            if (activeWebSocket === ws) {
                activeWebSocket = null
            }
            handleSocketDisconnect(
                candidates = candidates,
                failedIndex = index,
                token = token,
            )
        }
    }

    private fun handleSocketDisconnect(
        candidates: List<EndpointCandidate>,
        failedIndex: Int,
        token: String,
    ) {
        activeWebSocket = null
        val wasAuthenticated = isAuthenticated
        isAuthenticated = false

        if (isShuttingDown ||
            !ScreenStateReceiver.isScreenUnlocked(applicationContext) ||
            !ScreenStateReceiver.hasActiveWidgets(applicationContext)
        ) {
            shutdownAndStop()
            return
        }

        if (!wasAuthenticated && failedIndex + 1 < candidates.size) {
            openCandidate(candidates, index = failedIndex + 1, token = token)
            return
        }

        scheduleReconnect(candidates, token)
    }

    private fun scheduleReconnect(
        candidates: List<EndpointCandidate>,
        token: String,
    ) {
        if (isShuttingDown || reconnectJob?.isActive == true) return
        _statusFlow.value = RealtimeStatus(
            state = "Reconectando...",
            channel = activeChannel,
            detail = "Reintentando conexión WebSocket",
        )
        val delayMs = BACKOFF_DELAYS_MS[backoffIndex.coerceAtMost(BACKOFF_DELAYS_MS.lastIndex)]
        if (backoffIndex < BACKOFF_DELAYS_MS.lastIndex) {
            backoffIndex += 1
        }

        reconnectJob = serviceScope.launch {
            delay(delayMs)
            if (isShuttingDown ||
                !ScreenStateReceiver.isScreenUnlocked(applicationContext) ||
                !ScreenStateReceiver.hasActiveWidgets(applicationContext)
            ) {
                shutdownAndStop()
                return@launch
            }
            openCandidate(candidates, index = 0, token = token)
        }
    }

    private fun handleIncomingMessage(
        webSocket: WebSocket,
        rawText: String,
        token: String,
        channel: String,
        candidates: List<EndpointCandidate>,
    ) {
        val obj = runCatching { Json.parseToJsonElement(rawText).jsonObject }.getOrNull() ?: return
        when (obj["type"]?.jsonPrimitive?.content) {
            "auth_required" -> {
                val authMsg = buildJsonObject {
                    put("type", "auth")
                    put("access_token", token)
                }.toString()
                webSocket.send(authMsg)
            }

            "auth_ok" -> {
                handshakeTimeoutJob?.cancel()
                isAuthenticated = true
                backoffIndex = 0
                pendingPingId = -1
                val nowElapsed = SystemClock.elapsedRealtime()
                lastInboundMessageAtMs.set(nowElapsed)
                lastStateEventAtMs.set(nowElapsed)
                _statusFlow.value = RealtimeStatus(
                    state = "Conectado",
                    channel = channel,
                    detail = "Escuchando eventos en vivo",
                    lastEventAtMs = System.currentTimeMillis(),
                )
                sendGetStates(webSocket)
                sendSubscribeStateChanged(webSocket)
                startWatchdog(webSocket, candidates, token)
            }

            "auth_invalid" -> {
                handshakeTimeoutJob?.cancel()
                watchdogJob?.cancel()
                val msg = obj["message"]?.jsonPrimitive?.content ?: "Token inválido de Home Assistant."
                _statusFlow.value = RealtimeStatus(
                    state = "Error",
                    channel = channel,
                    detail = msg,
                )
                serviceScope.launch {
                    widgetStateStore.saveError(msg)
                    withTimeoutOrNull(WIDGET_UPDATE_TIMEOUT_MS) {
                        runCatching { dashboardWidget.updateAll(applicationContext) }
                    }
                    shutdownAndStop()
                }
            }

            "pong" -> {
                val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return
                if (id == pendingPingId) {
                    pendingPingId = -1
                    pingSentAtMs.set(0L)
                }
            }

            "result" -> {
                val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return
                val success = obj["success"]?.jsonPrimitive?.booleanOrNull ?: false
                if (id == pendingGetStatesId && success) {
                    lastStateEventAtMs.set(SystemClock.elapsedRealtime())
                    val resultArray = obj["result"] as? JsonArray ?: return
                    val parsedStates = resultArray.mapNotNull { element ->
                        (element as? JsonObject)?.let(::parseEntityObject)
                    }
                    val filtered = HaEntitiesConfig.filterTrackedStates(parsedStates)
                    serviceScope.launch {
                        widgetStateStore.saveSuccess(
                            entities = filtered,
                            connectionType = channel,
                        )
                        lastWidgetFlushAtMs.set(SystemClock.elapsedRealtime())
                        _statusFlow.value = _statusFlow.value.copy(
                            state = "Conectado",
                            channel = channel,
                            lastEventAtMs = System.currentTimeMillis(),
                        )
                        withTimeoutOrNull(WIDGET_UPDATE_TIMEOUT_MS) {
                            runCatching { dashboardWidget.updateAll(applicationContext) }
                        }
                    }
                }
            }

            "event" -> {
                val eventObj = obj["event"] as? JsonObject ?: return
                if (eventObj["event_type"]?.jsonPrimitive?.content != "state_changed") return
                val dataObj = eventObj["data"] as? JsonObject ?: return
                val newStateObj = dataObj["new_state"] as? JsonObject ?: return
                val entityState = parseEntityObject(newStateObj) ?: return
                if (!HaEntitiesConfig.isRealtimeTrackedEntity(entityState)) return

                lastStateEventAtMs.set(SystemClock.elapsedRealtime())
                val normalized = HaEntitiesConfig.trimEntityIfClimate(entityState)
                enqueueRealtimeUpdate(normalized, channel)
            }
        }
    }

    private fun startWatchdog(
        webSocket: WebSocket,
        candidates: List<EndpointCandidate>,
        token: String,
    ) {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            while (!isShuttingDown && isAuthenticated && activeWebSocket === webSocket) {
                delay(WATCHDOG_CHECK_INTERVAL_MS)
                if (isShuttingDown || !isAuthenticated || activeWebSocket !== webSocket) break

                val now = SystemClock.elapsedRealtime()
                val currentPingId = pendingPingId
                if (currentPingId != -1 && now - pingSentAtMs.get() >= PONG_TIMEOUT_MS) {
                    connectionGeneration.incrementAndGet()
                    isAuthenticated = false
                    pendingPingId = -1
                    runCatching { webSocket.close(1001, "Pong timeout") }
                    runCatching { webSocket.cancel() }
                    if (activeWebSocket === webSocket) {
                        activeWebSocket = null
                    }
                    scheduleReconnect(candidates, token)
                    break
                }

                if (currentPingId == -1 && now - lastInboundMessageAtMs.get() >= SILENCE_PING_AFTER_MS) {
                    sendHaPing(webSocket)
                }

                if (pendingPingId == -1 && now - lastStateEventAtMs.get() >= STALE_STATES_REFRESH_MS) {
                    sendGetStates(webSocket)
                }
            }
        }
    }

    private fun sendHaPing(webSocket: WebSocket) {
        val id = messageIdCounter.getAndIncrement()
        pendingPingId = id
        pingSentAtMs.set(SystemClock.elapsedRealtime())
        val payload = buildJsonObject {
            put("id", id)
            put("type", "ping")
        }.toString()
        if (!webSocket.send(payload)) {
            pendingPingId = -1
            pingSentAtMs.set(0L)
        }
    }

    private fun sendGetStates(webSocket: WebSocket) {
        val now = SystemClock.elapsedRealtime()
        val prev = lastGetStatesSentAtMs.get()
        if (now - prev < GET_STATES_DEBOUNCE_MS) return
        if (!lastGetStatesSentAtMs.compareAndSet(prev, now)) return

        val id = messageIdCounter.getAndIncrement()
        pendingGetStatesId = id
        val payload = buildJsonObject {
            put("id", id)
            put("type", "get_states")
        }.toString()
        webSocket.send(payload)
    }

    private fun sendSubscribeStateChanged(webSocket: WebSocket) {
        val id = messageIdCounter.getAndIncrement()
        val payload = buildJsonObject {
            put("id", id)
            put("type", "subscribe_events")
            put("event_type", "state_changed")
        }.toString()
        webSocket.send(payload)
    }

    private fun enqueueRealtimeUpdate(
        entityState: EntityState,
        channel: String,
    ) {
        serviceScope.launch {
            updatesMutex.withLock {
                pendingUpdates[entityState.entityId] = entityState
                if (throttleJob?.isActive == true) return@withLock
                throttleJob = serviceScope.launch {
                    while (!isShuttingDown) {
                        delay(COALESCE_DELAY_MS)
                        val elapsedSinceFlush = SystemClock.elapsedRealtime() - lastWidgetFlushAtMs.get()
                        if (elapsedSinceFlush in 0 until MIN_UPDATE_INTERVAL_MS) {
                            delay(MIN_UPDATE_INTERVAL_MS - elapsedSinceFlush)
                        }
                        val batch = updatesMutex.withLock {
                            if (pendingUpdates.isEmpty()) {
                                emptyMap()
                            } else {
                                pendingUpdates.toMap().also { pendingUpdates.clear() }
                            }
                        }
                        if (batch.isEmpty()) break
                        widgetStateStore.mergeSuccess(
                            updates = batch,
                            connectionType = channel,
                        )
                        lastWidgetFlushAtMs.set(SystemClock.elapsedRealtime())
                        _statusFlow.value = _statusFlow.value.copy(
                            state = "Conectado",
                            channel = channel,
                            lastEventAtMs = System.currentTimeMillis(),
                        )
                        withTimeoutOrNull(WIDGET_UPDATE_TIMEOUT_MS) {
                            runCatching { dashboardWidget.updateAll(applicationContext) }
                        }
                        val hasMore = updatesMutex.withLock { pendingUpdates.isNotEmpty() }
                        if (!hasMore) break
                    }
                }
            }
        }
    }

    private fun parseEntityObject(obj: JsonObject): EntityState? {
        val entityId = obj["entity_id"]?.jsonPrimitive?.content ?: return null
        val state = obj["state"]?.jsonPrimitive?.content.orEmpty()
        val attrsObj = obj["attributes"] as? JsonObject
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

    private fun buildEndpointCandidates(
        localUrl: String,
        externalUrl: String,
    ): List<EndpointCandidate> {
        val list = mutableListOf<EndpointCandidate>()
        val localWs = toWebSocketUrl(localUrl)
        if (localWs != null) {
            list += EndpointCandidate(
                wsUrl = localWs,
                channel = HaApiClient.CHANNEL_LOCAL,
                isLocal = true,
            )
        }
        val externalWs = toWebSocketUrl(externalUrl)
        if (externalWs != null && externalWs != localWs) {
            list += EndpointCandidate(
                wsUrl = externalWs,
                channel = HaApiClient.CHANNEL_EXTERNAL,
                isLocal = false,
            )
        }
        return list
    }

    private fun toWebSocketUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("https://", ignoreCase = true) ->
                "wss://${trimmed.substring(8)}/api/websocket"
            trimmed.startsWith("http://", ignoreCase = true) ->
                "ws://${trimmed.substring(7)}/api/websocket"
            trimmed.startsWith("wss://", ignoreCase = true) ||
                trimmed.startsWith("ws://", ignoreCase = true) ->
                "$trimmed/api/websocket"
            else -> null
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = manager
        initialNetworkObserved = false
        lastNetworkHandle = -1L
        runCatching {
            manager.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        networkCallbackRegistered = false
        runCatching {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        }
    }

    private fun shutdownAndStop() {
        if (isShuttingDown) return
        isShuttingDown = true
        connectionGeneration.incrementAndGet()
        connectJob?.cancel()
        reconnectJob?.cancel()
        handshakeTimeoutJob?.cancel()
        watchdogJob?.cancel()
        throttleJob?.cancel()
        pendingPingId = -1
        runCatching { activeWebSocket?.close(1000, "Screen off") }
        activeWebSocket = null
        if (_statusFlow.value.state != "Error") {
            _statusFlow.value = RealtimeStatus(
                state = "Detenido",
                detail = "Pantalla apagada o servicio detenido",
            )
        }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private data class EndpointCandidate(
        val wsUrl: String,
        val channel: String,
        val isLocal: Boolean,
    )

    companion object {
        private const val CHANNEL_ID = "ha_realtime_monitor"
        private const val NOTIFICATION_ID = 4201

        private const val ACTION_START = "cl.hauslink.hawidget.action.REALTIME_START"
        private const val ACTION_START_AND_SYNC = "cl.hauslink.hawidget.action.REALTIME_START_AND_SYNC"
        private const val ACTION_RESTART = "cl.hauslink.hawidget.action.REALTIME_RESTART"
        private const val ACTION_STOP = "cl.hauslink.hawidget.action.REALTIME_STOP"

        private const val LOCAL_CONNECT_TIMEOUT_MS = 2500L
        private const val LOCAL_WRITE_TIMEOUT_MS = 3000L
        private const val LOCAL_HANDSHAKE_TIMEOUT_MS = 4000L
        private const val EXTERNAL_CONNECT_TIMEOUT_MS = 5000L
        private const val EXTERNAL_WRITE_TIMEOUT_MS = 10000L
        private const val EXTERNAL_HANDSHAKE_TIMEOUT_MS = 7000L
        private const val PING_INTERVAL_SECONDS = 10L
        private const val COALESCE_DELAY_MS = 350L
        private const val MIN_UPDATE_INTERVAL_MS = 1000L
        private const val WIDGET_UPDATE_TIMEOUT_MS = 6000L
        private const val WATCHDOG_CHECK_INTERVAL_MS = 5000L
        private const val SILENCE_PING_AFTER_MS = 12_000L
        private const val PONG_TIMEOUT_MS = 4000L
        private const val STALE_STATES_REFRESH_MS = 15_000L
        private const val GET_STATES_DEBOUNCE_MS = 1000L

        private val BACKOFF_DELAYS_MS = longArrayOf(2000L, 5000L, 10000L)

        private val _statusFlow = MutableStateFlow(RealtimeStatus())
        val statusFlow: StateFlow<RealtimeStatus> = _statusFlow.asStateFlow()

        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            val powerManager = context.applicationContext.getSystemService(PowerManager::class.java)
                ?: return false
            return powerManager.isIgnoringBatteryOptimizations(context.packageName)
        }

        fun createBatteryOptimizationIntent(context: Context): Intent {
            return Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            )
        }

        fun createBatterySettingsFallbackIntent(): Intent {
            return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }

        fun startIfUnlocked(context: Context, forceSync: Boolean = true) {
            startInternal(
                context = context,
                action = if (forceSync) ACTION_START_AND_SYNC else ACTION_START,
            )
        }

        fun restartIfUnlocked(context: Context) {
            startInternal(
                context = context,
                action = ACTION_RESTART,
            )
        }

        private fun startInternal(context: Context, action: String) {
            val appContext = context.applicationContext
            if (!ScreenStateReceiver.isScreenUnlocked(appContext) ||
                !ScreenStateReceiver.hasActiveWidgets(appContext)
            ) {
                return
            }

            val intent = Intent(appContext, HaRealtimeService::class.java).apply {
                this.action = action
            }
            try {
                ContextCompat.startForegroundService(appContext, intent)
            } catch (e: Exception) {
                // Fallback when Android 12+/14+/15+ blocks background FGS start
                _statusFlow.value = RealtimeStatus(
                    state = "Bloqueado en segundo plano",
                    detail = "Activa Batería sin restricciones para iniciar al desbloquear (${e.javaClass.simpleName})",
                )
                HaSyncWorker.triggerNow(appContext)
            }
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            runCatching {
                appContext.stopService(Intent(appContext, HaRealtimeService::class.java))
            }
        }
    }
}
