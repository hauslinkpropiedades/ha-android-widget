package cl.hauslink.hawidget.widget

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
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
import androidx.glance.layout.wrapContentHeight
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private object BentoWidgetColors {
    val TextPrimary = ColorProvider(Color(0xFFF4F6F9))
    val TextSecondary = ColorProvider(Color(0xFF8E97A8))
    val TextLightMuted = ColorProvider(Color(0xFFCBD2DF))
    val IconMuted = ColorProvider(Color(0xFF6E788A))
    val DotOff = ColorProvider(Color(0xFF525C6E))
    val Emerald = ColorProvider(Color(0xFF10D08A))
    val Cyan = ColorProvider(Color(0xFF17A2E5))
    val HeatOrange = ColorProvider(Color(0xFFEA580C))
    val Amber = ColorProvider(Color(0xFFF5A623))
    val AlertRed = ColorProvider(Color(0xFFF87171))
    val White = ColorProvider(Color(0xFFFFFFFF))
}

private val LIGHT_DISPLAY_LABELS = mapOf(
    "switch.luces_estacionamiento_luces_estacionamiento" to "Estacionamiento",
    "switch.luces_frontis_y_living_luz_frontis_1" to "Frontis",
    "switch.luces_frontis_y_living_luz_frontis_2" to "Focos",
    "switch.luces_frontis_y_living_luz_living" to "Colgante",
)

private val LOW_FAN_MODES = setOf("low", "1%", "silent", "quiet", "lowest")

class HaDashboardWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = WidgetStateStore(context.applicationContext)
        val initialSnapshot = store.getSnapshot()

        provideContent {
            val snapshot by store.snapshotFlow.collectAsState(initial = initialSnapshot)
            BentoDashboardContent(snapshot = snapshot)
        }
    }
}

@Composable
private fun BentoDashboardContent(snapshot: WidgetStateSnapshot) {
    val widgetSize = LocalSize.current
    val isCompactHeight = widgetSize.height < 540.dp
    val isNarrowWidth = widgetSize.width < 325.dp

    val entities = snapshot.entities
    val powerEntity = entities[HaEntitiesConfig.POWER_WATTS]
    val voltageEntity = entities[HaEntitiesConfig.POWER_VOLTAGE]
    val currentEntity = entities[HaEntitiesConfig.POWER_CURRENT]
    val thresholdEntity = entities[HaEntitiesConfig.CURRENT_ALERT_THRESHOLD]
    val termoEntity = entities[HaEntitiesConfig.TERMO_SWITCH]
    val gateSensor = entities[HaEntitiesConfig.GATE_SENSOR]
    val mideaUnits = HaEntitiesConfig.resolveMideaUnits(entities)

    val rootPad = if (isCompactHeight) 6.dp else 8.dp
    val sectionGap = if (isCompactHeight) 5.dp else 6.dp
    val dinHeight = if (isCompactHeight) 78.dp else 88.dp

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ImageProvider(R.drawable.bg_widget_root))
            .padding(rootPad),
    ) {
        TopStatusBar(snapshot = snapshot)

        Spacer(GlanceModifier.height(sectionGap))

        MonitorDinCard(
            power = powerEntity,
            current = currentEntity,
            voltage = voltageEntity,
            threshold = thresholdEntity,
            termo = termoEntity,
            isCompact = isCompactHeight,
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(dinHeight),
        )

        Spacer(GlanceModifier.height(sectionGap))

        MideaClimateCard(
            units = mideaUnits,
            entities = entities,
            selectedZone = snapshot.selectedClimateZone,
            isCompact = isCompactHeight,
            isNarrow = isNarrowWidth,
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
        )

        Spacer(GlanceModifier.height(sectionGap))

        ControlHogarCard(
            entities = entities,
            temperatureSensors = snapshot.temperatureSensors,
            gateSensor = gateSensor,
            isCompact = isCompactHeight,
            isNarrow = isNarrowWidth,
            modifier = GlanceModifier
                .fillMaxWidth()
                .wrapContentHeight(),
        )
    }
}

@Composable
private fun TopStatusBar(snapshot: WidgetStateSnapshot) {
    val dotColor = if (snapshot.isConnected) {
        BentoWidgetColors.Emerald
    } else {
        BentoWidgetColors.AlertRed
    }
    val channelLabel = resolveConnectionChannelLabel(snapshot)
    val timeLabel = formatUpdatedTime(snapshot.updatedAtMillis)
    val statusText = if (snapshot.isConnected) {
        "Home Assistant · $channelLabel · $timeLabel"
    } else {
        "Home Assistant · Sin conexión · $timeLabel"
    }

    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(24.dp)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_dot),
            contentDescription = null,
            colorFilter = ColorFilter.tint(dotColor),
            modifier = GlanceModifier.size(8.dp),
        )
        Spacer(GlanceModifier.width(6.dp))
        Text(
            text = statusText,
            style = TextStyle(
                color = BentoWidgetColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(GlanceModifier.width(6.dp))
        Box(
            modifier = GlanceModifier
                .size(24.dp)
                .background(ImageProvider(R.drawable.bg_circle_btn))
                .clickable(actionRunCallback<RefreshWidgetAction>()),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = "Actualizar",
                colorFilter = ColorFilter.tint(BentoWidgetColors.TextLightMuted),
                modifier = GlanceModifier.size(13.dp),
            )
        }
    }
}

@Composable
private fun MonitorDinCard(
    power: EntityState?,
    current: EntityState?,
    voltage: EntityState?,
    threshold: EntityState?,
    termo: EntityState?,
    isCompact: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val pRaw = power?.state?.trim()?.lowercase().orEmpty()
    val online = isValidState(pRaw)
    val watts = if (online) pRaw.toDoubleOrNull()?.roundToInt() else null

    val cRaw = current?.state?.trim()?.lowercase().orEmpty()
    val cNum = if (isValidState(cRaw)) cRaw.toDoubleOrNull() else null
    val cUnit = current?.attributes?.get("unit_of_measurement")?.trim()?.lowercase().orEmpty().ifEmpty { "ma" }
    val ampsValue = cNum?.let { if (cUnit == "ma") it / 1000.0 else it }

    val vRaw = voltage?.state?.trim()?.lowercase().orEmpty()
    val volts = if (isValidState(vRaw)) vRaw.toDoubleOrNull()?.roundToInt() else null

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
    @DrawableRes val statusBgRes = when {
        !online -> R.drawable.bg_pill_neutral
        isCurrentAlert || isOverload -> R.drawable.bg_pill_red_dark
        isHigh -> R.drawable.bg_pill_amber_dark
        else -> R.drawable.bg_pill_green_dark
    }
    val statusFg = when {
        !online -> BentoWidgetColors.TextSecondary
        isCurrentAlert || isOverload -> BentoWidgetColors.AlertRed
        isHigh -> BentoWidgetColors.Amber
        else -> BentoWidgetColors.Emerald
    }

    val isTermoOn = termo?.state?.trim().equals("on", ignoreCase = true)
    val termoBgRes = if (isTermoOn) R.drawable.bg_termo_on else R.drawable.bg_termo_off
    val termoChipBgRes = if (isTermoOn) R.drawable.bg_termo_chip_on else R.drawable.bg_termo_chip_off
    val termoIconColor = if (isTermoOn) BentoWidgetColors.White else BentoWidgetColors.TextSecondary
    val termoTextColor = if (isTermoOn) BentoWidgetColors.White else BentoWidgetColors.TextLightMuted
    val termoChipTextColor = if (isTermoOn) BentoWidgetColors.White else BentoWidgetColors.TextSecondary

    val wattsText = watts?.let { "$it W" } ?: "-- W"
    val ampsText = ampsValue?.let { String.format(Locale.US, "%.2f A", it) } ?: "-- A"
    val voltsText = volts?.let { "$it V" } ?: "-- V"
    val valueFontSize = if (isCompact) 14.sp else 16.sp
    val labelFontSize = if (isCompact) 9.sp else 10.sp

    Column(
        modifier = modifier
            .background(ImageProvider(R.drawable.bg_card_dark))
            .padding(horizontal = 9.dp, vertical = if (isCompact) 6.dp else 8.dp),
    ) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(if (isCompact) 22.dp else 25.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_bolt),
                contentDescription = null,
                colorFilter = ColorFilter.tint(BentoWidgetColors.Emerald),
                modifier = GlanceModifier.size(13.dp),
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                text = "MONITOR DIN",
                style = TextStyle(
                    color = BentoWidgetColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(GlanceModifier.width(5.dp))
            Box(
                modifier = GlanceModifier
                    .background(ImageProvider(statusBgRes))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = statusLabel,
                    style = TextStyle(
                        color = statusFg,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
            Spacer(GlanceModifier.defaultWeight())
            Row(
                modifier = GlanceModifier
                    .height(if (isCompact) 22.dp else 24.dp)
                    .background(ImageProvider(termoBgRes))
                    .clickable(
                        actionRunCallback<ToggleTermoAction>(
                            actionParametersOf(
                                HaWidgetActionKeys.ENTITY_ID to HaEntitiesConfig.TERMO_SWITCH,
                            ),
                        ),
                    )
                    .padding(start = 7.dp, end = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_heater),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(termoIconColor),
                    modifier = GlanceModifier.size(12.dp),
                )
                Spacer(GlanceModifier.width(3.dp))
                Text(
                    text = "Termo",
                    style = TextStyle(
                        color = termoTextColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Spacer(GlanceModifier.width(5.dp))
                Box(
                    modifier = GlanceModifier
                        .background(ImageProvider(termoChipBgRes))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isTermoOn) "ON" else "OFF",
                        style = TextStyle(
                            color = termoChipTextColor,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(GlanceModifier.height(if (isCompact) 5.dp else 6.dp))

        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DinMetricSubCard(
                value = wattsText,
                label = "Potencia",
                valueColor = BentoWidgetColors.TextPrimary,
                valueFontSize = valueFontSize,
                labelFontSize = labelFontSize,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            DinMetricSubCard(
                value = ampsText,
                label = "Corriente",
                valueColor = if (isCurrentAlert) BentoWidgetColors.AlertRed else BentoWidgetColors.TextPrimary,
                valueFontSize = valueFontSize,
                labelFontSize = labelFontSize,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            DinMetricSubCard(
                value = voltsText,
                label = "Voltaje",
                valueColor = BentoWidgetColors.TextPrimary,
                valueFontSize = valueFontSize,
                labelFontSize = labelFontSize,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun DinMetricSubCard(
    value: String,
    label: String,
    valueColor: ColorProvider,
    valueFontSize: androidx.compose.ui.unit.TextUnit,
    labelFontSize: androidx.compose.ui.unit.TextUnit,
    modifier: GlanceModifier = GlanceModifier,
) {
    Column(
        modifier = modifier
            .background(ImageProvider(R.drawable.bg_subcard_dark))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = value,
            style = TextStyle(
                color = valueColor,
                fontSize = valueFontSize,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
        Text(
            text = label,
            style = TextStyle(
                color = BentoWidgetColors.TextSecondary,
                fontSize = labelFontSize,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun MideaClimateCard(
    units: List<ResolvedClimateUnit>,
    entities: Map<String, EntityState>,
    selectedZone: String,
    isCompact: Boolean,
    isNarrow: Boolean,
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
    val avgText = avgAmbient?.let { String.format(Locale.US, "%.1f°", it) } ?: "--°"
    val summaryText = "${onUnits.size}/${units.size} ON · $avgText prom."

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
        majorityValue(onUnits.map { it.mode }, listOf("cool", "heat", "auto")) ?: "cool"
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
    val activeMode = if (isMasterView) masterMode else selectedUnit.mode
    val activeFan = (if (isMasterView) masterFan else selectedUnit.fanMode).lowercase()
    val isPowerOn = if (isMasterView) onUnits.isNotEmpty() else selectedUnit.isOn

    val activeIsOff = activeMode == "off" || !canControl
    val activeIsCool = activeMode == "cool" && !activeIsOff
    val activeIsHeat = activeMode == "heat" && !activeIsOff
    val activeIsAuto = activeMode == "auto" && !activeIsOff

    val fanCheckUnits = if (isMasterView) onUnits else listOfNotNull(selectedUnit)
    val fanIsOnePercent = fanCheckUnits.any { unit ->
        val numId = HaEntitiesConfig.resolveMideaFanSpeedNumberId(unit.entityId, entities)
        val numVal = numId?.let { entities[it]?.state?.trim()?.toDoubleOrNull() }
        numVal != null && abs(numVal - 1.0) <= 0.05
    }
    val fanIsLow = activeFan in LOW_FAN_MODES || fanIsOnePercent
    val fanIsAuto = !fanIsOnePercent && activeFan == "auto"
    val fanIsMedium = !fanIsOnePercent && (activeFan == "medium" || activeFan == "med")
    val fanIsHigh = !fanIsOnePercent && activeFan == "high"

    val indirectWindActive = if (isMasterView) {
        onUnits.any { isUnitIndirectWindOn(it.entityId, entities) }
    } else {
        selectedUnit.isOn && isUnitIndirectWindOn(selectedUnit.entityId, entities)
    }

    val targetStr = activeTargetTemp?.let { formatTempCompact(it) } ?: "--°"
    val activeAmbientTemp = if (isMasterView) avgAmbient else selectedUnit.currentTemp
    val ambientStr = activeAmbientTemp?.let { String.format(Locale.US, "%.1f°", it) } ?: "--°"
    val targetSubLabel = if (isMasterView) "MAESTRO" else selectedUnit.label.uppercase(Locale.getDefault())
    val ambientHeading = if (isMasterView) "PROM. AMBIENTE" else "AMBIENTE"
    val targetTempColor = when {
        activeIsCool -> BentoWidgetColors.Cyan
        activeIsHeat -> BentoWidgetColors.HeatOrange
        activeIsAuto -> BentoWidgetColors.Amber
        else -> BentoWidgetColors.TextPrimary
    }
    val zoneParam = if (isMasterView) HaEntitiesConfig.CLIMATE_ZONE_ALL else selectedUnit.entityId
    val rowGap = if (isCompact) 5.dp else 6.dp
    val zoneRowHeight = if (isCompact) 26.dp else 29.dp
    val modeRowHeight = if (isCompact) 38.dp else 42.dp
    val fanRowHeight = if (isCompact) 26.dp else 30.dp
    val stepBtnSize = if (isCompact) 36.dp else 38.dp

    Column(
        modifier = modifier
            .background(ImageProvider(R.drawable.bg_card_dark))
            .padding(horizontal = 9.dp, vertical = if (isCompact) 6.dp else 8.dp),
    ) {
        // Header
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(if (isCompact) 18.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_ac),
                contentDescription = null,
                colorFilter = ColorFilter.tint(BentoWidgetColors.Cyan),
                modifier = GlanceModifier.size(13.dp),
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                text = "CLIMA · MIDEA",
                style = TextStyle(
                    color = BentoWidgetColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .background(ImageProvider(R.drawable.bg_pill_neutral))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = summaryText,
                    style = TextStyle(
                        color = BentoWidgetColors.TextLightMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
        }

        Spacer(GlanceModifier.height(rowGap))

        // Main temperature hero row: big setpoint + ambient avg + comfortable (-) (+) circles
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = GlanceModifier.defaultWeight(),
                horizontalAlignment = Alignment.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = targetStr,
                    style = TextStyle(
                        color = targetTempColor,
                        fontSize = if (isCompact) 26.sp else 30.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = targetSubLabel,
                    style = TextStyle(
                        color = BentoWidgetColors.TextSecondary,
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
                        color = BentoWidgetColors.TextSecondary,
                        fontSize = if (isNarrow) 8.sp else 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
                Text(
                    text = ambientStr,
                    style = TextStyle(
                        color = BentoWidgetColors.TextPrimary,
                        fontSize = if (isCompact) 16.sp else 18.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(stepBtnSize)
                        .background(ImageProvider(R.drawable.bg_circle_btn))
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
                            color = BentoWidgetColors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                        maxLines = 1,
                    )
                }
                Spacer(GlanceModifier.width(6.dp))
                Box(
                    modifier = GlanceModifier
                        .size(stepBtnSize)
                        .background(ImageProvider(R.drawable.bg_circle_btn))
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
                            color = BentoWidgetColors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(GlanceModifier.height(rowGap))

        // Zone selector 3x2 grid (Todos + 5 rooms with per-room temperature)
        val unit0 = units.getOrNull(0)
        val unit1 = units.getOrNull(1)
        val unit2 = units.getOrNull(2)
        val unit3 = units.getOrNull(3)
        val unit4 = units.getOrNull(4)

        Column(modifier = GlanceModifier.fillMaxWidth().wrapContentHeight()) {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(zoneRowHeight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ZoneGridChip(
                    label = "Todos",
                    trailingText = "${onUnits.size}/${units.size}",
                    isSelected = isMasterView,
                    isOn = onUnits.isNotEmpty(),
                    zoneKey = HaEntitiesConfig.CLIMATE_ZONE_ALL,
                    isNarrow = isNarrow,
                    modifier = GlanceModifier
                        .defaultWeight()
                        .fillMaxHeight(),
                )
                Spacer(GlanceModifier.width(4.dp))
                if (unit0 != null) {
                    ZoneUnitGridChip(
                        unit = unit0,
                        isSelected = selectedUnit?.entityId == unit0.entityId,
                        isNarrow = isNarrow,
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxHeight(),
                    )
                } else {
                    Spacer(GlanceModifier.defaultWeight())
                }
                Spacer(GlanceModifier.width(4.dp))
                if (unit1 != null) {
                    ZoneUnitGridChip(
                        unit = unit1,
                        isSelected = selectedUnit?.entityId == unit1.entityId,
                        isNarrow = isNarrow,
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxHeight(),
                    )
                } else {
                    Spacer(GlanceModifier.defaultWeight())
                }
            }

            Spacer(GlanceModifier.height(4.dp))

            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(zoneRowHeight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (unit2 != null) {
                    ZoneUnitGridChip(
                        unit = unit2,
                        isSelected = selectedUnit?.entityId == unit2.entityId,
                        isNarrow = isNarrow,
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxHeight(),
                    )
                } else {
                    Spacer(GlanceModifier.defaultWeight())
                }
                Spacer(GlanceModifier.width(4.dp))
                if (unit3 != null) {
                    ZoneUnitGridChip(
                        unit = unit3,
                        isSelected = selectedUnit?.entityId == unit3.entityId,
                        isNarrow = isNarrow,
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxHeight(),
                    )
                } else {
                    Spacer(GlanceModifier.defaultWeight())
                }
                Spacer(GlanceModifier.width(4.dp))
                if (unit4 != null) {
                    ZoneUnitGridChip(
                        unit = unit4,
                        isSelected = selectedUnit?.entityId == unit4.entityId,
                        isNarrow = isNarrow,
                        modifier = GlanceModifier
                            .defaultWeight()
                            .fillMaxHeight(),
                    )
                } else {
                    Spacer(GlanceModifier.defaultWeight())
                }
            }
        }

        Spacer(GlanceModifier.height(rowGap))

        // Mode buttons + prominent ENCENDER / APAGAR button (4 equal-width columns)
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(modeRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HvacModeTileButton(
                label = "Frío",
                isActive = activeIsCool,
                activeBgRes = R.drawable.bg_mode_cool,
                mode = "cool",
                zone = zoneParam,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            HvacModeTileButton(
                label = "Calor",
                isActive = activeIsHeat,
                activeBgRes = R.drawable.bg_mode_heat,
                mode = "heat",
                zone = zoneParam,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            HvacModeTileButton(
                label = "Auto",
                isActive = activeIsAuto,
                activeBgRes = R.drawable.bg_mode_auto,
                mode = "auto",
                zone = zoneParam,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight()
                    .background(
                        ImageProvider(
                            if (isPowerOn) R.drawable.bg_btn_power_off else R.drawable.bg_btn_power_on,
                        ),
                    )
                    .clickable(
                        actionRunCallback<ClimateToggleAction>(
                            actionParametersOf(
                                HaWidgetActionKeys.CLIMATE_ZONE to zoneParam,
                                HaWidgetActionKeys.CLIMATE_POWER_ACTION to if (isPowerOn) {
                                    HaWidgetActionKeys.POWER_ACTION_OFF
                                } else {
                                    HaWidgetActionKeys.POWER_ACTION_ON
                                },
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (isPowerOn) "APAGAR" else "ENCENDER",
                    style = TextStyle(
                        color = BentoWidgetColors.White,
                        fontSize = if (isNarrow) 9.sp else 10.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
            }
        }

        Spacer(GlanceModifier.height(rowGap))

        // Fan speed segmented control + indirect wind toggle/indicator
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(fanRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight()
                    .background(ImageProvider(R.drawable.bg_segmented_track))
                    .padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FanSegmentButton(
                    label = "Auto",
                    fanMode = "auto",
                    isActive = fanIsAuto,
                    zone = zoneParam,
                    isNarrow = isNarrow,
                    modifier = GlanceModifier
                        .defaultWeight()
                        .fillMaxHeight(),
                )
                FanSegmentButton(
                    label = "Bajo 1%",
                    fanMode = "low",
                    isActive = fanIsLow,
                    zone = zoneParam,
                    isNarrow = isNarrow,
                    modifier = GlanceModifier
                        .defaultWeight()
                        .fillMaxHeight(),
                )
                FanSegmentButton(
                    label = "Medio",
                    fanMode = "medium",
                    isActive = fanIsMedium,
                    zone = zoneParam,
                    isNarrow = isNarrow,
                    modifier = GlanceModifier
                        .defaultWeight()
                        .fillMaxHeight(),
                )
                FanSegmentButton(
                    label = "Alto",
                    fanMode = "high",
                    isActive = fanIsHigh,
                    zone = zoneParam,
                    isNarrow = isNarrow,
                    modifier = GlanceModifier
                        .defaultWeight()
                        .fillMaxHeight(),
                )
            }

            Spacer(GlanceModifier.width(5.dp))

            Box(
                modifier = GlanceModifier
                    .width(if (isCompact) 28.dp else 32.dp)
                    .fillMaxHeight()
                    .background(
                        ImageProvider(
                            if (indirectWindActive) R.drawable.bg_wind_active else R.drawable.bg_subcard_dark,
                        ),
                    )
                    .clickable(
                        actionRunCallback<ClimateToggleIndirectWindAction>(
                            actionParametersOf(HaWidgetActionKeys.CLIMATE_ZONE to zoneParam),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_wind),
                    contentDescription = "Viento indirecto",
                    colorFilter = ColorFilter.tint(
                        if (indirectWindActive) BentoWidgetColors.Cyan else BentoWidgetColors.IconMuted,
                    ),
                    modifier = GlanceModifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
private fun ZoneUnitGridChip(
    unit: ResolvedClimateUnit,
    isSelected: Boolean,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val tempLabel = unit.currentTemp?.let { "${it.roundToInt()}°" } ?: "--°"
    ZoneGridChip(
        label = unit.label,
        trailingText = tempLabel,
        isSelected = isSelected,
        isOn = unit.isOn,
        zoneKey = unit.entityId,
        isNarrow = isNarrow,
        modifier = modifier,
    )
}

@Composable
private fun ZoneGridChip(
    label: String,
    trailingText: String,
    isSelected: Boolean,
    isOn: Boolean,
    zoneKey: String,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val bgRes = if (isSelected) R.drawable.bg_zone_chip_selected else R.drawable.bg_zone_chip
    val fg = if (isSelected) BentoWidgetColors.TextPrimary else BentoWidgetColors.TextLightMuted
    val trailingFg = if (isSelected) BentoWidgetColors.TextPrimary else BentoWidgetColors.TextSecondary
    val dotTint = if (isOn) BentoWidgetColors.Cyan else BentoWidgetColors.DotOff

    Row(
        modifier = modifier
            .background(ImageProvider(bgRes))
            .clickable(
                actionRunCallback<SelectClimateZoneAction>(
                    actionParametersOf(HaWidgetActionKeys.CLIMATE_ZONE to zoneKey),
                ),
            )
            .padding(horizontal = if (isNarrow) 5.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_dot),
            contentDescription = null,
            colorFilter = ColorFilter.tint(dotTint),
            modifier = GlanceModifier.size(5.dp),
        )
        Spacer(GlanceModifier.width(4.dp))
        Text(
            text = label,
            style = TextStyle(
                color = fg,
                fontSize = if (isNarrow) 9.sp else 10.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(GlanceModifier.width(2.dp))
        Text(
            text = trailingText,
            style = TextStyle(
                color = trailingFg,
                fontSize = if (isNarrow) 8.5.sp else 9.5.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.End,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun HvacModeTileButton(
    label: String,
    isActive: Boolean,
    @DrawableRes activeBgRes: Int,
    mode: String,
    zone: String,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val bgRes = if (isActive) activeBgRes else R.drawable.bg_mode_inactive
    Box(
        modifier = modifier
            .background(ImageProvider(bgRes))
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
                color = if (isActive) BentoWidgetColors.White else BentoWidgetColors.TextLightMuted,
                fontSize = if (isNarrow) 10.sp else 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun FanSegmentButton(
    label: String,
    fanMode: String,
    isActive: Boolean,
    zone: String,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val baseModifier = if (isActive) {
        modifier.background(ImageProvider(R.drawable.bg_segment_cyan))
    } else {
        modifier
    }
    Box(
        modifier = baseModifier.clickable(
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
                color = if (isActive) BentoWidgetColors.White else BentoWidgetColors.TextSecondary,
                fontSize = if (isNarrow) 8.5.sp else 9.5.sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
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
    isCompact: Boolean,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val lightIds = HaEntitiesConfig.LIGHT_ENTITY_IDS
    val activeLightsCount = lightIds.count {
        entities[it]?.state?.trim().equals("on", ignoreCase = true)
    }

    val sensorsPadded = (0 until 5).map { idx ->
        temperatureSensors.getOrNull(idx) ?: HaEntitiesConfig.TEMPERATURE_SENSORS.getOrNull(idx)?.let { cfg ->
            ResolvedTemperatureSensor(
                entityId = cfg.entityId,
                shortLabel = cfg.shortLabel,
                temperature = null,
            )
        } ?: ResolvedTemperatureSensor(
            entityId = "sensor.placeholder_$idx",
            shortLabel = "--",
            temperature = null,
        )
    }

    val rowGap = if (isCompact) 4.dp else 5.dp
    val lightRowHeight = if (isCompact) 34.dp else 37.dp
    val sensorRowHeight = if (isCompact) 42.dp else 45.dp

    Column(
        modifier = modifier
            .background(ImageProvider(R.drawable.bg_card_dark))
            .padding(horizontal = 9.dp, vertical = if (isCompact) 6.dp else 7.dp),
    ) {
        // Header
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_home_switch),
                contentDescription = null,
                colorFilter = ColorFilter.tint(BentoWidgetColors.Amber),
                modifier = GlanceModifier.size(13.dp),
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                text = "CONTROL HOGAR",
                style = TextStyle(
                    color = BentoWidgetColors.TextPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .background(ImageProvider(R.drawable.bg_pill_neutral))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "$activeLightsCount/${lightIds.size}",
                    style = TextStyle(
                        color = if (activeLightsCount > 0) BentoWidgetColors.Amber else BentoWidgetColors.TextLightMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }

        Spacer(GlanceModifier.height(rowGap))

        // Lights 2x2 grid (compact single-line buttons, no vertical bloat)
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(lightRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LightTileButton(
                entityId = lightIds[0],
                label = resolveLightDisplayLabel(lightIds[0]),
                isOn = entities[lightIds[0]]?.state?.trim().equals("on", ignoreCase = true),
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            LightTileButton(
                entityId = lightIds[1],
                label = resolveLightDisplayLabel(lightIds[1]),
                isOn = entities[lightIds[1]]?.state?.trim().equals("on", ignoreCase = true),
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
        }

        Spacer(GlanceModifier.height(rowGap))

        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(lightRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LightTileButton(
                entityId = lightIds[2],
                label = resolveLightDisplayLabel(lightIds[2]),
                isOn = entities[lightIds[2]]?.state?.trim().equals("on", ignoreCase = true),
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            LightTileButton(
                entityId = lightIds[3],
                label = resolveLightDisplayLabel(lightIds[3]),
                isOn = entities[lightIds[3]]?.state?.trim().equals("on", ignoreCase = true),
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
        }

        Spacer(GlanceModifier.height(if (isCompact) 5.dp else 6.dp))

        // 3x2 grid: 5 temperature sensors + Portón in bottom-right cell (compact uniform cells)
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(sensorRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TemperatureSensorCell(
                sensor = sensorsPadded[0],
                isCompact = isCompact,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            TemperatureSensorCell(
                sensor = sensorsPadded[1],
                isCompact = isCompact,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            TemperatureSensorCell(
                sensor = sensorsPadded[2],
                isCompact = isCompact,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
        }

        Spacer(GlanceModifier.height(rowGap))

        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(sensorRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TemperatureSensorCell(
                sensor = sensorsPadded[3],
                isCompact = isCompact,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            TemperatureSensorCell(
                sensor = sensorsPadded[4],
                isCompact = isCompact,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
            Spacer(GlanceModifier.width(5.dp))
            GateCellButton(
                gateSensor = gateSensor,
                isCompact = isCompact,
                isNarrow = isNarrow,
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun LightTileButton(
    entityId: String,
    label: String,
    isOn: Boolean,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val bgRes = if (isOn) R.drawable.bg_light_on else R.drawable.bg_light_off
    val iconColor = if (isOn) BentoWidgetColors.Amber else BentoWidgetColors.IconMuted
    val textColor = if (isOn) BentoWidgetColors.TextPrimary else BentoWidgetColors.TextLightMuted
    val fontSize = when {
        label.length > 12 && isNarrow -> 9.5.sp
        label.length > 12 -> 10.sp
        else -> 11.sp
    }

    Row(
        modifier = modifier
            .background(ImageProvider(bgRes))
            .clickable(
                actionRunCallback<ToggleLightAction>(
                    actionParametersOf(HaWidgetActionKeys.ENTITY_ID to entityId),
                ),
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_bulb),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconColor),
            modifier = GlanceModifier.size(15.dp),
        )
        Spacer(GlanceModifier.width(5.dp))
        Text(
            text = label,
            style = TextStyle(
                color = textColor,
                fontSize = fontSize,
                fontWeight = if (isOn) FontWeight.Bold else FontWeight.Medium,
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        if (isOn) {
            Spacer(GlanceModifier.width(4.dp))
            Image(
                provider = ImageProvider(R.drawable.ic_toggle_on),
                contentDescription = "Encendido",
                modifier = GlanceModifier
                    .width(26.dp)
                    .height(15.dp),
            )
        }
    }
}

@Composable
private fun TemperatureSensorCell(
    sensor: ResolvedTemperatureSensor,
    isCompact: Boolean,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val tempText = sensor.temperature?.let { String.format(Locale.US, "%.1f°", it) } ?: "--°"

    Row(
        modifier = modifier
            .background(ImageProvider(R.drawable.bg_sensor_cell))
            .padding(horizontal = if (isNarrow) 5.dp else 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_thermometer),
            contentDescription = null,
            colorFilter = ColorFilter.tint(BentoWidgetColors.TextSecondary),
            modifier = GlanceModifier.size(if (isCompact) 12.dp else 14.dp),
        )
        Spacer(GlanceModifier.width(3.dp))
        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sensor.shortLabel,
                style = TextStyle(
                    color = BentoWidgetColors.TextSecondary,
                    fontSize = if (isNarrow) 8.5.sp else 9.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
            Text(
                text = tempText,
                style = TextStyle(
                    color = BentoWidgetColors.TextPrimary,
                    fontSize = if (isCompact) 11.sp else 12.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun GateCellButton(
    gateSensor: EntityState?,
    isCompact: Boolean,
    isNarrow: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val gateRaw = gateSensor?.state?.trim()?.lowercase().orEmpty()
    val isGateUnavail = !isValidState(gateRaw)
    val isGateOpen = !isGateUnavail && (
        gateRaw == "on" ||
            gateRaw == "open" ||
            gateRaw == "opening" ||
            gateRaw == "closing"
        )

    @DrawableRes val cellBgRes = when {
        isGateOpen -> R.drawable.bg_gate_open
        isGateUnavail -> R.drawable.bg_sensor_cell
        else -> R.drawable.bg_gate_closed
    }
    @DrawableRes val pillBgRes = when {
        isGateOpen -> R.drawable.bg_gate_pill_open
        isGateUnavail -> R.drawable.bg_pill_neutral
        else -> R.drawable.bg_pill_green_dark
    }
    val iconColor = when {
        isGateOpen -> BentoWidgetColors.Amber
        isGateUnavail -> BentoWidgetColors.IconMuted
        else -> BentoWidgetColors.Emerald
    }
    val pillText = when {
        isGateOpen -> "● Abierto"
        isGateUnavail -> "● Offline"
        else -> "● Cerrado"
    }

    Row(
        modifier = modifier
            .background(ImageProvider(cellBgRes))
            .clickable(
                actionRunCallback<TriggerGateAction>(
                    actionParametersOf(HaWidgetActionKeys.ENTITY_ID to HaEntitiesConfig.GATE_SWITCH),
                ),
            )
            .padding(horizontal = if (isNarrow) 5.dp else 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_gate),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconColor),
            modifier = GlanceModifier.size(if (isCompact) 13.dp else 15.dp),
        )
        Spacer(GlanceModifier.width(3.dp))
        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Portón",
                style = TextStyle(
                    color = BentoWidgetColors.TextPrimary,
                    fontSize = if (isCompact) 9.5.sp else 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
            Spacer(GlanceModifier.height(1.dp))
            Box(
                modifier = GlanceModifier
                    .background(ImageProvider(pillBgRes))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = pillText,
                    style = TextStyle(
                        color = iconColor,
                        fontSize = if (isNarrow) 7.sp else 7.5.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

private fun isValidState(raw: String?): Boolean {
    val normalized = raw?.trim()?.lowercase().orEmpty()
    return normalized.isNotBlank() &&
        normalized != "unavailable" &&
        normalized != "unknown" &&
        normalized != "none"
}

private fun resolveConnectionChannelLabel(snapshot: WidgetStateSnapshot): String {
    val raw = snapshot.connectionType.trim()
    return when {
        raw.contains("local", ignoreCase = true) -> "Local"
        raw.contains("extern", ignoreCase = true) -> "Externa"
        raw.isNotBlank() -> raw
        else -> "Local"
    }
}

private fun resolveLightDisplayLabel(entityId: String): String =
    LIGHT_DISPLAY_LABELS[entityId]
        ?: HaEntitiesConfig.resolveLightLabel(entityId).replaceFirstChar { it.uppercase() }

private fun isUnitIndirectWindOn(
    climateEntityId: String,
    entities: Map<String, EntityState>,
): Boolean {
    val attr = entities[climateEntityId]?.attributes?.get("indirect_wind")?.trim()?.lowercase()
    if (attr == "true" || attr == "on") return true
    return HaEntitiesConfig.resolveMideaAuxSwitches(climateEntityId, entities)
        .indirectWindSwitches
        .any { it.state.trim().equals("on", ignoreCase = true) }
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
