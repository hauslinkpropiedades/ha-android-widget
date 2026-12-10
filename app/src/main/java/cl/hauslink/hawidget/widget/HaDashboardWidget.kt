package cl.hauslink.hawidget.widget

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import cl.hauslink.hawidget.R
import cl.hauslink.hawidget.data.EntityState
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.ResolvedClimateUnit
import cl.hauslink.hawidget.data.ResolvedTemperatureSensor
import cl.hauslink.hawidget.data.WidgetStateSnapshot
import cl.hauslink.hawidget.data.WidgetStateStore
import cl.hauslink.hawidget.ui.CamerasActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private object BraunWidgetColors {
    val Canvas = ColorProvider(Color(0xFFE8E6E1))
    val Card = ColorProvider(Color(0xFFF4F3EF))
    val Inset = ColorProvider(Color(0xFFE5E3DD))
    val Divider = ColorProvider(Color(0xFFD5D2CA))
    val TextPrimary = ColorProvider(Color(0xFF1C1C1A))
    val TextSecondary = ColorProvider(Color(0xFF6E6D68))
    val AccentDark = ColorProvider(Color(0xFF1C1C1A))
    val OnAccentDark = ColorProvider(Color(0xFFF4F3EF))
    val CoolBlue = ColorProvider(Color(0xFF2563EB))
    val CoolBlueBg = ColorProvider(Color(0x1A2563EB))
    val HeatOrange = ColorProvider(Color(0xFFEA580C))
    val HeatOrangeBg = ColorProvider(Color(0x1AEA580C))
    val AutoAmber = ColorProvider(Color(0xFFD97706))
    val AutoAmberBg = ColorProvider(Color(0x24F59E0B))
    val LightOnBg = ColorProvider(Color(0xFFEAB308))
    val LightOnText = ColorProvider(Color(0xFF1A1A1A))
    val Green = ColorProvider(Color(0xFF2E8B57))
    val AlertRed = ColorProvider(Color(0xFFDC2626))
    val AlertRedBg = ColorProvider(Color(0x20DC2626))
    val SensorTrayBg = ColorProvider(Color(0xFFECEAE4))
    val SensorChipBg = ColorProvider(Color(0xFFFAF9F6))
    val White = ColorProvider(Color(0xFFFFFFFF))
}

class HaDashboardWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = WidgetStateStore(context.applicationContext)
        val initialSnapshot = store.getSnapshot()

        provideContent {
            val snapshot by store.snapshotFlow.collectAsState(initial = initialSnapshot)
            BraunDashboardContent(snapshot = snapshot)
        }
    }
}

@Composable
private fun BraunDashboardContent(snapshot: WidgetStateSnapshot) {
    val widgetSize = LocalSize.current
    val availHeight = (widgetSize.height - 62.dp).coerceAtLeast(320.dp)
    val row1Height = (availHeight * 0.22f).coerceAtLeast(94.dp)
    val row2Height = (availHeight * 0.37f).coerceAtLeast(154.dp)
    val showFanRow = row2Height >= 216.dp
    val isCompactHeight = availHeight < 420.dp

    val entities = snapshot.entities
    val weatherEntity = entities[HaEntitiesConfig.WEATHER]
        ?: entities[HaEntitiesConfig.WEATHER_FALLBACK_KEY]
        ?: entities.values.firstOrNull { it.entityId.startsWith("weather.") }

    val powerEntity = entities[HaEntitiesConfig.POWER_WATTS]
    val voltageEntity = entities[HaEntitiesConfig.POWER_VOLTAGE]
    val currentEntity = entities[HaEntitiesConfig.POWER_CURRENT]
    val thresholdEntity = entities[HaEntitiesConfig.CURRENT_ALERT_THRESHOLD]
    val gateSensor = entities[HaEntitiesConfig.GATE_SENSOR]
    val gateSwitch = entities[HaEntitiesConfig.GATE_SWITCH]

    val mideaUnits = HaEntitiesConfig.resolveMideaUnits(entities)

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(BraunWidgetColors.Canvas)
            .cornerRadius(18.dp)
            .padding(8.dp),
    ) {
        TopStatusBar(snapshot = snapshot)

        Spacer(GlanceModifier.height(6.dp))

        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(row1Height),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeatherCard(
                weather = weatherEntity,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(6.dp))
            MonitorDinCard(
                power = powerEntity,
                current = currentEntity,
                voltage = voltageEntity,
                threshold = thresholdEntity,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
        }

        Spacer(GlanceModifier.height(6.dp))

        MideaClimateCard(
            units = mideaUnits,
            selectedZone = snapshot.selectedClimateZone,
            showFanRow = showFanRow,
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(row2Height),
        )

        Spacer(GlanceModifier.height(6.dp))

        ControlHogarCard(
            entities = entities,
            temperatureSensors = snapshot.temperatureSensors,
            gateSensor = gateSensor,
            gateSwitch = gateSwitch,
            widgetWidth = widgetSize.width,
            isCompactHeight = isCompactHeight,
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
        )
    }
}

@Composable
private fun TopStatusBar(snapshot: WidgetStateSnapshot) {
    val context = LocalContext.current
    val dotColor = if (snapshot.isConnected) {
        BraunWidgetColors.Green
    } else {
        BraunWidgetColors.AlertRed
    }
    val channelLabel = if (snapshot.isConnected && snapshot.connectionType.isNotBlank()) {
        snapshot.connectionType
    } else {
        "Sin conexión"
    }
    val timeLabel = formatUpdatedTime(snapshot.updatedAtMillis)

    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(28.dp)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = GlanceModifier
                .size(8.dp)
                .background(dotColor)
                .cornerRadius(4.dp),
        ) {}
        Spacer(GlanceModifier.width(6.dp))
        Text(
            text = "$channelLabel · $timeLabel",
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(GlanceModifier.width(6.dp))
        Box(
            modifier = GlanceModifier
                .background(BraunWidgetColors.AccentDark)
                .cornerRadius(8.dp)
                .clickable(actionStartActivity(CamerasActivity.createLaunchIntent(context)))
                .padding(horizontal = 9.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Cámaras",
                style = TextStyle(
                    color = BraunWidgetColors.OnAccentDark,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
        }
        Spacer(GlanceModifier.width(5.dp))
        Box(
            modifier = GlanceModifier
                .background(BraunWidgetColors.Inset)
                .cornerRadius(8.dp)
                .clickable(actionRunCallback<RefreshWidgetAction>())
                .padding(horizontal = 9.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Refrescar",
                style = TextStyle(
                    color = BraunWidgetColors.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun WeatherCard(
    weather: EntityState?,
    modifier: GlanceModifier = GlanceModifier,
) {
    val rawCondition = weather?.state?.lowercase()?.takeIf {
        it.isNotBlank() && it != "unavailable" && it != "unknown"
    }
    val tempValue = weather?.attributes?.get("temperature")?.toDoubleOrNull()
    val tempText = tempValue?.let { "${it.roundToInt()}°C" } ?: "--°C"
    val conditionText = translateWeatherCondition(rawCondition)

    val humidity = weather?.attributes?.get("humidity")?.toDoubleOrNull()?.roundToInt()
    val windSpeed = weather?.attributes?.get("wind_speed")?.toDoubleOrNull()?.roundToInt()
    val windUnit = weather?.attributes?.get("wind_speed_unit")?.trim()?.takeIf { it.isNotEmpty() } ?: "km/h"
    val secondaryLine = buildString {
        if (humidity != null) append("${humidity}%")
        if (windSpeed != null) {
            if (isNotEmpty()) append(" · ")
            append("$windSpeed $windUnit")
        }
        if (isEmpty()) append("--% · -- $windUnit")
    }

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(weatherConditionDrawable(rawCondition)),
                contentDescription = conditionText,
                modifier = GlanceModifier.size(32.dp),
            )
            Spacer(GlanceModifier.width(6.dp))
            Text(
                text = tempText,
                style = TextStyle(
                    color = BraunWidgetColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
        }
        Spacer(GlanceModifier.height(4.dp))
        Text(
            text = conditionText,
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(2.dp))
        Text(
            text = secondaryLine,
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 11.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun MonitorDinCard(
    power: EntityState?,
    current: EntityState?,
    voltage: EntityState?,
    threshold: EntityState?,
    modifier: GlanceModifier = GlanceModifier,
) {
    val pRaw = power?.state?.lowercase().orEmpty()
    val online = pRaw.isNotBlank() && pRaw != "unavailable" && pRaw != "unknown" && pRaw != "none"
    val watts = if (online) pRaw.toDoubleOrNull()?.roundToInt() else null

    val cRaw = current?.state?.lowercase().orEmpty()
    val cValid = cRaw.isNotBlank() && cRaw != "unavailable" && cRaw != "unknown" && cRaw != "none"
    val cNum = if (cValid) cRaw.toDoubleOrNull() else null
    val cUnit = current?.attributes?.get("unit_of_measurement")?.trim()?.lowercase().orEmpty().ifEmpty { "ma" }
    val ampsValue = cNum?.let { if (cUnit == "ma") it / 1000.0 else it }

    val vRaw = voltage?.state?.lowercase().orEmpty()
    val vValid = vRaw.isNotBlank() && vRaw != "unavailable" && vRaw != "unknown" && vRaw != "none"
    val volts = if (vValid) vRaw.toDoubleOrNull()?.roundToInt() else null

    val thresholdAmps = threshold?.state?.toDoubleOrNull() ?: HaEntitiesConfig.DEFAULT_CURRENT_ALERT_AMPS
    val isCurrentAlert = ampsValue != null && ampsValue >= thresholdAmps
    val isOverload = watts != null && watts >= 4500
    val isHigh = watts != null && watts >= 2500 && watts < 4500

    val statusLabel = when {
        !online -> "Offline"
        isCurrentAlert -> "Alerta"
        isOverload -> "Sobrecarga"
        isHigh -> "Alto"
        else -> "Normal"
    }
    val pillBg = when {
        !online -> BraunWidgetColors.Inset
        isCurrentAlert || isOverload -> BraunWidgetColors.AlertRedBg
        isHigh -> BraunWidgetColors.HeatOrangeBg
        else -> BraunWidgetColors.Inset
    }
    val pillFg = when {
        !online -> BraunWidgetColors.TextSecondary
        isCurrentAlert || isOverload -> BraunWidgetColors.AlertRed
        isHigh -> BraunWidgetColors.HeatOrange
        else -> BraunWidgetColors.Green
    }

    val wattsText = watts?.let { "$it W" } ?: "-- W"
    val ampsText = ampsValue?.let { String.format(Locale.US, "%.2f A", it) } ?: "-- A"
    val voltsText = volts?.let { "$it V" } ?: "-- V"

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "MONITOR DIN",
                style = TextStyle(
                    color = BraunWidgetColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .background(pillBg)
                    .cornerRadius(8.dp)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = statusLabel,
                    style = TextStyle(
                        color = pillFg,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }

        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = wattsText,
                style = TextStyle(
                    color = BraunWidgetColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp)
                    .height(1.dp)
                    .background(BraunWidgetColors.Divider),
            ) {}
            Text(
                text = ampsText,
                style = TextStyle(
                    color = if (isCurrentAlert) BraunWidgetColors.AlertRed else BraunWidgetColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp)
                    .height(1.dp)
                    .background(BraunWidgetColors.Divider),
            ) {}
            Text(
                text = voltsText,
                style = TextStyle(
                    color = BraunWidgetColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MideaClimateCard(
    units: List<ResolvedClimateUnit>,
    selectedZone: String,
    showFanRow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val onlineUnits = units.filter { it.exists }
    val onUnits = onlineUnits.filter { it.isOn }
    val selectedUnit = if (selectedZone != HaEntitiesConfig.CLIMATE_ZONE_ALL) {
        units.firstOrNull { it.entityId == selectedZone }
    } else {
        null
    }
    val isMasterView = selectedUnit == null
    val canControl = if (isMasterView) onlineUnits.isNotEmpty() else selectedUnit.exists

    val ambientValues = onlineUnits.mapNotNull { it.currentTemp }
    val avgAmbient = ambientValues.takeIf { it.isNotEmpty() }?.average()

    val minTemp = onlineUnits.maxOfOrNull { it.minTemp } ?: 16.0
    val maxTemp = onlineUnits.minOfOrNull { it.maxTemp } ?: 30.0
    val safeMin = if (minTemp <= maxTemp) minTemp else 16.0
    val safeMax = if (minTemp <= maxTemp) maxTemp else 30.0
    val step = onlineUnits.firstOrNull()?.step ?: 0.5

    val targetPool = (onUnits.ifEmpty { onlineUnits }).mapNotNull { it.targetTemp }
    val rawMasterTarget = targetPool.takeIf { it.isNotEmpty() }?.average()
    val masterTarget = rawMasterTarget?.let {
        ((it / step).roundToInt() * step).coerceIn(safeMin, safeMax)
    }

    val masterMode = if (onUnits.isEmpty()) {
        "off"
    } else if (onUnits.all { it.mode == onUnits.first().mode }) {
        onUnits.first().mode
    } else {
        majorityValue(onUnits.map { it.mode }, listOf("heat", "cool", "auto")) ?: "cool"
    }

    val fanPool = (onUnits.ifEmpty { onlineUnits }).map { it.fanMode }
    val masterFan = majorityValue(fanPool) ?: "auto"

    val activeTargetTemp = if (isMasterView) {
        masterTarget
    } else {
        selectedUnit.targetTemp?.let {
            val uMin = if (selectedUnit.minTemp <= selectedUnit.maxTemp) selectedUnit.minTemp else 16.0
            val uMax = if (selectedUnit.minTemp <= selectedUnit.maxTemp) selectedUnit.maxTemp else 30.0
            ((it / selectedUnit.step).roundToInt() * selectedUnit.step).coerceIn(uMin, uMax)
        }
    }
    val activeAmbientTemp = if (isMasterView) avgAmbient else selectedUnit.currentTemp
    val activeMode = if (isMasterView) masterMode else selectedUnit.mode
    val activeFan = (if (isMasterView) masterFan else selectedUnit.fanMode).lowercase()
    val isPowerOn = if (isMasterView) onUnits.isNotEmpty() else selectedUnit.isOn

    val activeIsCool = activeMode == "cool"
    val activeIsHeat = activeMode == "heat"
    val activeIsAuto = activeMode == "auto"
    val activeIsOff = activeMode == "off" || !canControl

    val modeLabel = when (activeMode) {
        "cool" -> "Frío"
        "heat" -> "Calor"
        "auto" -> "Auto"
        "off" -> "OFF"
        else -> if (canControl) activeMode.replaceFirstChar { it.uppercase() } else "OFF"
    }
    val statusBadgeText = if (isMasterView) {
        if (onUnits.isEmpty()) "OFF" else "$modeLabel · ${onUnits.size}/${units.size}"
    } else {
        modeLabel
    }

    val badgeBg = when {
        activeIsOff -> BraunWidgetColors.Inset
        activeIsCool -> BraunWidgetColors.CoolBlueBg
        activeIsHeat -> BraunWidgetColors.HeatOrangeBg
        activeIsAuto -> BraunWidgetColors.AutoAmberBg
        else -> BraunWidgetColors.Inset
    }
    val badgeFg = when {
        activeIsOff -> BraunWidgetColors.TextSecondary
        activeIsCool -> BraunWidgetColors.CoolBlue
        activeIsHeat -> BraunWidgetColors.HeatOrange
        activeIsAuto -> BraunWidgetColors.AutoAmber
        else -> BraunWidgetColors.Green
    }

    val targetStr = activeTargetTemp?.let { formatTempCompact(it) } ?: "--°"
    val ambientStr = activeAmbientTemp?.let { String.format(Locale.US, "%.1f°", it) } ?: "--°"
    val targetSubLabel = if (isMasterView) "MAESTRO" else selectedUnit.label.uppercase(Locale.getDefault())
    val ambientHeading = if (isMasterView) "PROM. AMBIENTE" else "AMBIENTE"
    val zoneParam = if (isMasterView) HaEntitiesConfig.CLIMATE_ZONE_ALL else selectedUnit.entityId

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        // Header row
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "CLIMA · MIDEA",
                style = TextStyle(
                    color = BraunWidgetColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .background(badgeBg)
                    .cornerRadius(8.dp)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = statusBadgeText,
                    style = TextStyle(
                        color = badgeFg,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }

        // Center row: target temp + ambient avg + +/- touch buttons
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = GlanceModifier.defaultWeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = targetStr,
                    style = TextStyle(
                        color = if (activeIsOff) BraunWidgetColors.TextSecondary else badgeFg,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = targetSubLabel,
                    style = TextStyle(
                        color = BraunWidgetColors.TextSecondary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }

            Column(
                modifier = GlanceModifier.defaultWeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = ambientHeading,
                    style = TextStyle(
                        color = BraunWidgetColors.TextSecondary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = ambientStr,
                    style = TextStyle(
                        color = BraunWidgetColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = GlanceModifier
                        .width(40.dp)
                        .height(34.dp)
                        .background(BraunWidgetColors.Inset)
                        .cornerRadius(10.dp)
                        .clickable(
                            actionRunCallback<ClimateTempDeltaAction>(
                                actionParametersOf(
                                    HaWidgetActionKeys.CLIMATE_ZONE to zoneParam,
                                    HaWidgetActionKeys.TEMP_DIRECTION to -1,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "−",
                        style = TextStyle(
                            color = BraunWidgetColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                        maxLines = 1,
                    )
                }
                Spacer(GlanceModifier.width(6.dp))
                Box(
                    modifier = GlanceModifier
                        .width(40.dp)
                        .height(34.dp)
                        .background(BraunWidgetColors.Inset)
                        .cornerRadius(10.dp)
                        .clickable(
                            actionRunCallback<ClimateTempDeltaAction>(
                                actionParametersOf(
                                    HaWidgetActionKeys.CLIMATE_ZONE to zoneParam,
                                    HaWidgetActionKeys.TEMP_DIRECTION to 1,
                                ),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "+",
                        style = TextStyle(
                            color = BraunWidgetColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        // Zone selector (2 compact rows x 3 pills)
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            val masterDot = modeDotColor(masterMode, onUnits.isNotEmpty())
            val unit0 = units[0]
            val unit1 = units[1]
            val unit2 = units[2]
            val unit3 = units[3]
            val unit4 = units[4]

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZonePillButton(
                    label = "Todos",
                    trailingText = "${onUnits.size}/${units.size}",
                    isSelected = isMasterView,
                    dotColor = masterDot,
                    zoneKey = HaEntitiesConfig.CLIMATE_ZONE_ALL,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(4.dp))
                ZoneUnitPill(
                    unit = unit0,
                    isSelected = selectedUnit?.entityId == unit0.entityId,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(4.dp))
                ZoneUnitPill(
                    unit = unit1,
                    isSelected = selectedUnit?.entityId == unit1.entityId,
                    modifier = GlanceModifier.defaultWeight(),
                )
            }

            Spacer(GlanceModifier.height(4.dp))

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZoneUnitPill(
                    unit = unit2,
                    isSelected = selectedUnit?.entityId == unit2.entityId,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(4.dp))
                ZoneUnitPill(
                    unit = unit3,
                    isSelected = selectedUnit?.entityId == unit3.entityId,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(4.dp))
                ZoneUnitPill(
                    unit = unit4,
                    isSelected = selectedUnit?.entityId == unit4.entityId,
                    modifier = GlanceModifier.defaultWeight(),
                )
            }
        }

        Spacer(GlanceModifier.height(6.dp))

        // Action row (Frío, Calor, Auto, ON/OFF) + optional Fan row
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HvacModeButton(
                    label = "Frío",
                    isActive = activeIsCool && !activeIsOff,
                    activeBg = BraunWidgetColors.CoolBlue,
                    mode = "cool",
                    zone = zoneParam,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(5.dp))
                HvacModeButton(
                    label = "Calor",
                    isActive = activeIsHeat && !activeIsOff,
                    activeBg = BraunWidgetColors.HeatOrange,
                    mode = "heat",
                    zone = zoneParam,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(5.dp))
                HvacModeButton(
                    label = "Auto",
                    isActive = activeIsAuto && !activeIsOff,
                    activeBg = BraunWidgetColors.AutoAmber,
                    mode = "auto",
                    zone = zoneParam,
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(5.dp))
                Box(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .height(32.dp)
                        .background(if (isPowerOn) BraunWidgetColors.Green else BraunWidgetColors.Inset)
                        .cornerRadius(8.dp)
                        .clickable(
                            actionRunCallback<ClimateToggleAction>(
                                actionParametersOf(HaWidgetActionKeys.CLIMATE_ZONE to zoneParam),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isPowerOn) "ON" else "OFF",
                        style = TextStyle(
                            color = if (isPowerOn) BraunWidgetColors.White else BraunWidgetColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                        maxLines = 1,
                    )
                }
            }

            if (showFanRow) {
                Spacer(GlanceModifier.height(4.dp))
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FanSpeedButton(
                        label = "Auto",
                        fanMode = "auto",
                        isActive = activeFan == "auto",
                        zone = zoneParam,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Spacer(GlanceModifier.width(4.dp))
                    FanSpeedButton(
                        label = "Bajo",
                        fanMode = "low",
                        isActive = activeFan == "low",
                        zone = zoneParam,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Spacer(GlanceModifier.width(4.dp))
                    FanSpeedButton(
                        label = "Medio",
                        fanMode = "medium",
                        isActive = activeFan == "medium",
                        zone = zoneParam,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                    Spacer(GlanceModifier.width(4.dp))
                    FanSpeedButton(
                        label = "Alto",
                        fanMode = "high",
                        isActive = activeFan == "high",
                        zone = zoneParam,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoneUnitPill(
    unit: ResolvedClimateUnit,
    isSelected: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val tempLabel = unit.currentTemp?.let { "${it.roundToInt()}°" } ?: "--°"
    ZonePillButton(
        label = unit.label,
        trailingText = tempLabel,
        isSelected = isSelected,
        dotColor = modeDotColor(unit.mode, unit.isOn),
        zoneKey = unit.entityId,
        modifier = modifier,
    )
}

@Composable
private fun ZonePillButton(
    label: String,
    trailingText: String,
    isSelected: Boolean,
    dotColor: ColorProvider,
    zoneKey: String,
    modifier: GlanceModifier = GlanceModifier,
) {
    val bg = if (isSelected) BraunWidgetColors.AccentDark else BraunWidgetColors.Inset
    val fg = if (isSelected) BraunWidgetColors.OnAccentDark else BraunWidgetColors.TextPrimary
    val subFg = if (isSelected) BraunWidgetColors.OnAccentDark else BraunWidgetColors.TextSecondary

    Row(
        modifier = modifier
            .height(26.dp)
            .background(bg)
            .cornerRadius(7.dp)
            .clickable(
                actionRunCallback<SelectClimateZoneAction>(
                    actionParametersOf(HaWidgetActionKeys.CLIMATE_ZONE to zoneKey),
                ),
            )
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = GlanceModifier
                .size(6.dp)
                .background(dotColor)
                .cornerRadius(3.dp),
        ) {}
        Spacer(GlanceModifier.width(4.dp))
        Text(
            text = label,
            style = TextStyle(
                color = fg,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Text(
            text = trailingText,
            style = TextStyle(
                color = subFg,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun HvacModeButton(
    label: String,
    isActive: Boolean,
    activeBg: ColorProvider,
    mode: String,
    zone: String,
    modifier: GlanceModifier = GlanceModifier,
) {
    Box(
        modifier = modifier
            .height(32.dp)
            .background(if (isActive) activeBg else BraunWidgetColors.Inset)
            .cornerRadius(8.dp)
            .clickable(
                actionRunCallback<ClimateSetModeAction>(
                    actionParametersOf(
                        HaWidgetActionKeys.CLIMATE_ZONE to zone,
                        HaWidgetActionKeys.HVAC_MODE to mode,
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = if (isActive) BraunWidgetColors.White else BraunWidgetColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun FanSpeedButton(
    label: String,
    fanMode: String,
    isActive: Boolean,
    zone: String,
    modifier: GlanceModifier = GlanceModifier,
) {
    Box(
        modifier = modifier
            .height(25.dp)
            .background(if (isActive) BraunWidgetColors.AccentDark else BraunWidgetColors.Inset)
            .cornerRadius(6.dp)
            .clickable(
                actionRunCallback<ClimateSetFanAction>(
                    actionParametersOf(
                        HaWidgetActionKeys.CLIMATE_ZONE to zone,
                        HaWidgetActionKeys.FAN_MODE to fanMode,
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = if (isActive) BraunWidgetColors.OnAccentDark else BraunWidgetColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun ControlHogarCard(
    entities: Map<String, EntityState>,
    temperatureSensors: List<ResolvedTemperatureSensor>,
    gateSensor: EntityState?,
    gateSwitch: EntityState?,
    widgetWidth: Dp,
    isCompactHeight: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val lightIds = HaEntitiesConfig.LIGHT_ENTITY_IDS
    val activeLightsCount = lightIds.count {
        entities[it]?.state.equals("on", ignoreCase = true)
    }
    val lightRows = lightIds.chunked(2)

    val gateRaw = gateSensor?.state?.lowercase().orEmpty()
    val gateSwitchRaw = gateSwitch?.state?.lowercase().orEmpty()
    val isGateUnavail = gateRaw.isBlank() || gateRaw == "unavailable" || gateRaw == "unknown"
    val isGateOpen = gateRaw == "on" ||
        gateRaw == "open" ||
        gateRaw == "opening" ||
        gateRaw == "closing" ||
        gateSwitchRaw == "on"

    val gateLabel = when {
        isGateUnavail -> "Portón · Sin señal"
        isGateOpen -> "Portón · Abierto"
        else -> "Portón · Cerrado"
    }
    val gateBg = if (isGateOpen) BraunWidgetColors.HeatOrange else BraunWidgetColors.Inset
    val gateFg = if (isGateOpen) BraunWidgetColors.White else BraunWidgetColors.TextPrimary
    val gateDot = when {
        isGateUnavail -> BraunWidgetColors.TextSecondary
        isGateOpen -> BraunWidgetColors.White
        else -> BraunWidgetColors.Green
    }
    val useSingleSensorRow = widgetWidth >= 270.dp
    val gateButtonHeight = if (isCompactHeight) 32.dp else 36.dp

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        // Header row
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "CONTROL HOGAR",
                style = TextStyle(
                    color = BraunWidgetColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(GlanceModifier.width(6.dp))
            Text(
                text = "$activeLightsCount/${lightIds.size}",
                style = TextStyle(
                    color = BraunWidgetColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            if (activeLightsCount > 0) {
                Box(
                    modifier = GlanceModifier
                        .background(BraunWidgetColors.AccentDark)
                        .cornerRadius(8.dp)
                        .clickable(actionRunCallback<TurnOffAllLightsAction>())
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Apagar",
                        style = TextStyle(
                            color = BraunWidgetColors.OnAccentDark,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(GlanceModifier.height(4.dp))

        // Uniform 2x2 lights grid occupying remaining flexible height
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
        ) {
            lightRows.forEachIndexed { rowIndex, pair ->
                if (rowIndex > 0) {
                    Spacer(GlanceModifier.height(4.dp))
                }
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .defaultWeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LightTileButton(
                        entityId = pair[0],
                        label = HaEntitiesConfig.resolveLightLabel(pair[0]),
                        isOn = entities[pair[0]]?.state.equals("on", ignoreCase = true),
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxHeight(),
                    )
                    Spacer(GlanceModifier.width(6.dp))
                    if (pair.size > 1) {
                        LightTileButton(
                            entityId = pair[1],
                            label = HaEntitiesConfig.resolveLightLabel(pair[1]),
                            isOn = entities[pair[1]]?.state.equals("on", ignoreCase = true),
                            modifier = GlanceModifier
                                .defaultWeight()
                                .fillMaxHeight(),
                        )
                    } else {
                        Spacer(GlanceModifier.defaultWeight())
                    }
                }
            }
        }

        Spacer(GlanceModifier.height(4.dp))

        AmbientTempSensorsStrip(
            sensors = temperatureSensors,
            useSingleRow = useSingleSensorRow,
            isCompactHeight = isCompactHeight,
            modifier = GlanceModifier.fillMaxWidth(),
        )

        Spacer(GlanceModifier.height(if (isCompactHeight) 4.dp else 5.dp))

        // Proportionate full-width Portón button
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(gateButtonHeight)
                .background(gateBg)
                .cornerRadius(9.dp)
                .clickable(
                    actionRunCallback<TriggerGateAction>(
                        actionParametersOf(HaWidgetActionKeys.ENTITY_ID to HaEntitiesConfig.GATE_SWITCH),
                    ),
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = GlanceModifier
                    .size(7.dp)
                    .background(gateDot)
                    .cornerRadius(4.dp),
            ) {}
            Spacer(GlanceModifier.width(6.dp))
            Text(
                text = gateLabel,
                style = TextStyle(
                    color = gateFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AmbientTempSensorsStrip(
    sensors: List<ResolvedTemperatureSensor>,
    useSingleRow: Boolean,
    isCompactHeight: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    Column(
        modifier = modifier
            .background(BraunWidgetColors.SensorTrayBg)
            .cornerRadius(9.dp)
            .padding(2.dp),
    ) {
        if (useSingleRow) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                sensors.forEachIndexed { index, sensor ->
                    if (index > 0) {
                        Spacer(GlanceModifier.width(3.dp))
                    }
                    AmbientTempChipVertical(
                        sensor = sensor,
                        chipHeight = if (isCompactHeight) 28.dp else 30.dp,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                }
            }
        } else {
            val topRow = sensors.take(3)
            val bottomRow = sensors.drop(3)
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                topRow.forEachIndexed { index, sensor ->
                    if (index > 0) {
                        Spacer(GlanceModifier.width(3.dp))
                    }
                    AmbientTempChipInline(
                        sensor = sensor,
                        modifier = GlanceModifier.defaultWeight(),
                    )
                }
            }
            if (bottomRow.isNotEmpty()) {
                Spacer(GlanceModifier.height(2.dp))
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    bottomRow.forEachIndexed { index, sensor ->
                        if (index > 0) {
                            Spacer(GlanceModifier.width(3.dp))
                        }
                        AmbientTempChipInline(
                            sensor = sensor,
                            modifier = GlanceModifier.defaultWeight(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AmbientTempChipVertical(
    sensor: ResolvedTemperatureSensor,
    chipHeight: Dp,
    modifier: GlanceModifier = GlanceModifier,
) {
    val tempText = sensor.temperature?.let { String.format(Locale.US, "%.1f°", it) } ?: "--°"

    Column(
        modifier = modifier
            .height(chipHeight)
            .background(BraunWidgetColors.SensorChipBg)
            .cornerRadius(7.dp)
            .padding(horizontal = 2.dp, vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = sensor.shortLabel,
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 8.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
        Text(
            text = tempText,
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun AmbientTempChipInline(
    sensor: ResolvedTemperatureSensor,
    modifier: GlanceModifier = GlanceModifier,
) {
    val tempText = sensor.temperature?.let { String.format(Locale.US, "%.1f°", it) } ?: "--°"

    Row(
        modifier = modifier
            .height(22.dp)
            .background(BraunWidgetColors.SensorChipBg)
            .cornerRadius(6.dp)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = sensor.shortLabel,
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.width(3.dp))
        Text(
            text = tempText,
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun LightTileButton(
    entityId: String,
    label: String,
    isOn: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val bgColor = if (isOn) BraunWidgetColors.LightOnBg else BraunWidgetColors.Inset
    val fgColor = if (isOn) BraunWidgetColors.LightOnText else BraunWidgetColors.TextSecondary
    val dotColor = if (isOn) BraunWidgetColors.LightOnText else BraunWidgetColors.Divider
    val fontSize = if (label.length > 14) 10.sp else 11.sp

    Row(
        modifier = modifier
            .background(bgColor)
            .cornerRadius(10.dp)
            .clickable(
                actionRunCallback<ToggleLightAction>(
                    actionParametersOf(HaWidgetActionKeys.ENTITY_ID to entityId),
                ),
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = GlanceModifier
                .size(6.dp)
                .background(dotColor)
                .cornerRadius(3.dp),
        ) {}
        Spacer(GlanceModifier.width(4.dp))
        Text(
            text = label,
            style = TextStyle(
                color = fgColor,
                fontSize = fontSize,
                fontWeight = if (isOn) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

private fun modeDotColor(mode: String, isOn: Boolean): ColorProvider {
    if (!isOn) return BraunWidgetColors.TextSecondary
    return when (mode) {
        "cool" -> BraunWidgetColors.CoolBlue
        "heat" -> BraunWidgetColors.HeatOrange
        "auto" -> BraunWidgetColors.AutoAmber
        else -> BraunWidgetColors.Green
    }
}

private fun majorityValue(values: List<String>, tieOrder: List<String> = emptyList()): String? {
    if (values.isEmpty()) return null
    val counts = linkedMapOf<String, Int>()
    values.forEach { v -> counts[v] = (counts[v] ?: 0) + 1 }
    var best: String? = null
    var bestCount = -1
    counts.forEach { (value, count) ->
        if (count > bestCount) {
            best = value
            bestCount = count
        } else if (count == bestCount && best != null) {
            val valRank = tieOrder.indexOf(value)
            val bestRank = tieOrder.indexOf(best)
            if (valRank != -1 && (bestRank == -1 || valRank < bestRank)) {
                best = value
            }
        }
    }
    return best
}

private fun formatTempCompact(temp: Double): String {
    val roundedHalf = (temp * 2.0).roundToInt() / 2.0
    return if (roundedHalf % 1.0 == 0.0) {
        "${roundedHalf.roundToInt()}°"
    } else {
        String.format(Locale.US, "%.1f°", roundedHalf)
    }
}

private fun formatUpdatedTime(updatedAtMillis: Long): String {
    if (updatedAtMillis <= 0L) return "--:--"
    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return formatter.format(Date(updatedAtMillis))
}

@DrawableRes
private fun weatherConditionDrawable(rawCondition: String?): Int {
    return when (rawCondition?.lowercase()) {
        "sunny" -> R.drawable.ic_weather_sunny
        "clear-night" -> R.drawable.ic_weather_clear_night
        "cloudy" -> R.drawable.ic_weather_cloudy
        "rainy", "pouring" -> R.drawable.ic_weather_rainy
        "lightning", "lightning-rainy" -> R.drawable.ic_weather_lightning
        "snowy", "snowy-rainy", "hail" -> R.drawable.ic_weather_snowy
        "fog" -> R.drawable.ic_weather_fog
        "windy", "windy-variant" -> R.drawable.ic_weather_windy
        else -> R.drawable.ic_weather_partly_cloudy
    }
}

private fun translateWeatherCondition(rawCondition: String?): String {
    return when (rawCondition?.lowercase()) {
        "sunny" -> "Soleado"
        "clear-night" -> "Despejado"
        "partlycloudy" -> "Parcialmente nublado"
        "cloudy" -> "Nublado"
        "rainy" -> "Lluvia"
        "pouring" -> "Lluvia intensa"
        "lightning", "lightning-rainy" -> "Tormenta"
        "fog" -> "Niebla"
        "windy" -> "Viento"
        "windy-variant" -> "Ventoso"
        "snowy" -> "Nieve"
        "snowy-rainy" -> "Aguanieve"
        "hail" -> "Granizo"
        null, "", "unavailable", "unknown" -> "Sin datos"
        else -> rawCondition.replaceFirstChar { it.uppercase() }
    }
}
