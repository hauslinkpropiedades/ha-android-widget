package cl.hauslink.hawidget.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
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
import cl.hauslink.hawidget.data.ClimateEntityConfig
import cl.hauslink.hawidget.data.EntityState
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.LightEntityConfig
import cl.hauslink.hawidget.data.WidgetStateSnapshot
import cl.hauslink.hawidget.data.WidgetStateStore
import cl.hauslink.hawidget.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private object BraunWidgetColors {
    val Canvas = ColorProvider(Color(0xFFE8E6E1))
    val Card = ColorProvider(Color(0xFFF4F3EF))
    val Inset = ColorProvider(Color(0xFFE5E3DD))
    val TextPrimary = ColorProvider(Color(0xFF1C1C1A))
    val TextSecondary = ColorProvider(Color(0xFF6E6D68))
    val AccentDark = ColorProvider(Color(0xFF1C1C1A))
    val OnAccentDark = ColorProvider(Color(0xFFF4F3EF))
    val HeatingOrGateOpen = ColorProvider(Color(0xFFEA580C))
    val LightOn = ColorProvider(Color(0xFFEAB308))
    val ConnectedOrGateClosed = ColorProvider(Color(0xFF2E8B57))
    val OfflineOrError = ColorProvider(Color(0xFFDC2626))
}

class HaDashboardWidget : GlanceAppWidget() {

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
    val entities = snapshot.entities
    val weatherEntity = entities[HaEntitiesConfig.WEATHER]
    val powerEntity = entities[HaEntitiesConfig.POWER_WATTS]
    val voltageEntity = entities[HaEntitiesConfig.POWER_VOLTAGE]
    val currentEntity = entities[HaEntitiesConfig.POWER_CURRENT]
    val energyEntity = entities[HaEntitiesConfig.DIN_ENERGY_AUTO_KEY]
    val climateConfig = HaEntitiesConfig.CLIMATES.first()
    val climateEntity = entities[climateConfig.entityId]
    val gateSensor = entities[HaEntitiesConfig.GATE_SENSOR]

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(BraunWidgetColors.Canvas)
            .cornerRadius(18.dp)
            .padding(10.dp),
    ) {
        TopStatusBar(snapshot = snapshot)
        Spacer(GlanceModifier.height(8.dp))

        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeatherCard(
                weather = weatherEntity,
                modifier = GlanceModifier.defaultWeight(),
            )
            Spacer(GlanceModifier.width(8.dp))
            DinEnergyCard(
                power = powerEntity,
                voltage = voltageEntity,
                current = currentEntity,
                energy = energyEntity,
                modifier = GlanceModifier.defaultWeight(),
            )
        }

        Spacer(GlanceModifier.height(8.dp))

        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MideaClimateCard(
                config = climateConfig,
                climate = climateEntity,
                modifier = GlanceModifier.defaultWeight(),
            )
            Spacer(GlanceModifier.width(8.dp))
            GateAndCamerasCard(
                gateSensor = gateSensor,
                modifier = GlanceModifier.defaultWeight(),
            )
        }

        Spacer(GlanceModifier.height(8.dp))

        LightsCard(entities = entities)
    }
}

@Composable
private fun TopStatusBar(snapshot: WidgetStateSnapshot) {
    val dotColor = if (snapshot.isConnected) {
        BraunWidgetColors.ConnectedOrGateClosed
    } else {
        BraunWidgetColors.OfflineOrError
    }
    val channelLabel = when {
        snapshot.isConnected && snapshot.connectionType.isNotBlank() -> snapshot.connectionType
        snapshot.connectionType.isNotBlank() -> "Sin conexión"
        else -> "Sin conexión"
    }
    val timeLabel = formatUpdatedTime(snapshot.updatedAtMillis)

    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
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
            text = channelLabel,
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.width(6.dp))
        Text(
            text = timeLabel,
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 11.sp,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.defaultWeight())
        Box(
            modifier = GlanceModifier
                .background(BraunWidgetColors.Inset)
                .cornerRadius(8.dp)
                .clickable(actionRunCallback<RefreshWidgetAction>())
                .padding(horizontal = 10.dp, vertical = 5.dp),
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
    val tempValue = weather?.attributes?.get("temperature")?.toDoubleOrNull()
    val tempText = tempValue?.let { "${it.roundToInt()}°" } ?: "--°"
    val conditionText = translateWeatherCondition(weather?.state)

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(10.dp),
    ) {
        Text(
            text = "CLIMA",
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            text = tempText,
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(2.dp))
        Text(
            text = conditionText,
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 11.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun DinEnergyCard(
    power: EntityState?,
    voltage: EntityState?,
    current: EntityState?,
    energy: EntityState?,
    modifier: GlanceModifier = GlanceModifier,
) {
    val powerText = formatPower(power)
    val voltageText = formatMetric(voltage, "V", decimals = 0)
    val secondaryRightText = if (energy != null) {
        formatMetric(energy, "kWh", decimals = 1)
    } else {
        formatMetric(current, "A", decimals = 1)
    }

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(10.dp),
    ) {
        Text(
            text = "ENERGÍA DIN",
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            text = powerText,
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            text = "$voltageText · $secondaryRightText",
            style = TextStyle(
                color = BraunWidgetColors.TextSecondary,
                fontSize = 11.sp,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun MideaClimateCard(
    config: ClimateEntityConfig,
    climate: EntityState?,
    modifier: GlanceModifier = GlanceModifier,
) {
    val hvacState = climate?.state?.lowercase().orEmpty()
    val isAvailable = hvacState.isNotBlank() && hvacState != "unavailable" && hvacState != "unknown"
    val isOn = isAvailable && hvacState != "off"
    val isHeating = hvacState == "heat"

    val currentTemp = climate?.attributes?.get("current_temperature")?.toDoubleOrNull()
    val targetTemp = climate?.attributes?.get("temperature")?.toDoubleOrNull()
    val currentStr = currentTemp?.let { "${it.roundToInt()}°" } ?: "--°"
    val targetStr = targetTemp?.let { "${it.roundToInt()}°" } ?: "--°"

    val toggleBg = when {
        isHeating -> BraunWidgetColors.HeatingOrGateOpen
        isOn -> BraunWidgetColors.AccentDark
        else -> BraunWidgetColors.Inset
    }
    val toggleFg = if (isOn) BraunWidgetColors.OnAccentDark else BraunWidgetColors.TextPrimary
    val tempAccent = if (isHeating) BraunWidgetColors.HeatingOrGateOpen else BraunWidgetColors.TextPrimary

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(10.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = config.label.uppercase(Locale.getDefault()),
                style = TextStyle(
                    color = BraunWidgetColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .size(7.dp)
                    .background(
                        when {
                            isHeating -> BraunWidgetColors.HeatingOrGateOpen
                            isOn -> BraunWidgetColors.ConnectedOrGateClosed
                            else -> BraunWidgetColors.TextSecondary
                        },
                    )
                    .cornerRadius(4.dp),
            ) {}
        }

        Spacer(GlanceModifier.height(4.dp))

        Text(
            text = "$currentStr → $targetStr",
            style = TextStyle(
                color = tempAccent,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )

        Spacer(GlanceModifier.height(8.dp))

        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = GlanceModifier
                    .defaultWeight()
                    .background(toggleBg)
                    .cornerRadius(8.dp)
                    .clickable(
                        actionRunCallback<ClimateToggleAction>(
                            actionParametersOf(HaWidgetActionKeys.ENTITY_ID to config.entityId),
                        ),
                    )
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (isOn) "ON" else "OFF",
                    style = TextStyle(
                        color = toggleFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
            }

            Spacer(GlanceModifier.width(4.dp))

            Box(
                modifier = GlanceModifier
                    .width(28.dp)
                    .background(BraunWidgetColors.Inset)
                    .cornerRadius(8.dp)
                    .clickable(
                        actionRunCallback<ClimateTempDeltaAction>(
                            actionParametersOf(
                                HaWidgetActionKeys.ENTITY_ID to config.entityId,
                                HaWidgetActionKeys.TEMP_DELTA to -1,
                            ),
                        ),
                    )
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "−",
                    style = TextStyle(
                        color = BraunWidgetColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
            }

            Spacer(GlanceModifier.width(4.dp))

            Box(
                modifier = GlanceModifier
                    .width(28.dp)
                    .background(BraunWidgetColors.Inset)
                    .cornerRadius(8.dp)
                    .clickable(
                        actionRunCallback<ClimateTempDeltaAction>(
                            actionParametersOf(
                                HaWidgetActionKeys.ENTITY_ID to config.entityId,
                                HaWidgetActionKeys.TEMP_DELTA to 1,
                            ),
                        ),
                    )
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "+",
                    style = TextStyle(
                        color = BraunWidgetColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun GateAndCamerasCard(
    gateSensor: EntityState?,
    modifier: GlanceModifier = GlanceModifier,
) {
    val rawState = gateSensor?.state?.lowercase().orEmpty()
    val isOpen = rawState == "on" || rawState == "open"
    val isClosed = rawState == "off" || rawState == "closed"

    val gateStatusLabel = when {
        isOpen -> "Abierto"
        isClosed -> "Cerrado"
        else -> "--"
    }
    val gateAccent = when {
        isOpen -> BraunWidgetColors.HeatingOrGateOpen
        isClosed -> BraunWidgetColors.ConnectedOrGateClosed
        else -> BraunWidgetColors.TextSecondary
    }
    val gateButtonBg = if (isOpen) BraunWidgetColors.HeatingOrGateOpen else BraunWidgetColors.Inset
    val gateButtonFg = if (isOpen) BraunWidgetColors.OnAccentDark else BraunWidgetColors.TextPrimary

    Column(
        modifier = modifier
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(10.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "PORTÓN",
                style = TextStyle(
                    color = BraunWidgetColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Box(
                modifier = GlanceModifier
                    .size(7.dp)
                    .background(gateAccent)
                    .cornerRadius(4.dp),
            ) {}
        }

        Spacer(GlanceModifier.height(3.dp))

        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(gateButtonBg)
                .cornerRadius(8.dp)
                .clickable(
                    actionRunCallback<TriggerGateAction>(
                        actionParametersOf(HaWidgetActionKeys.ENTITY_ID to HaEntitiesConfig.GATE_SWITCH),
                    ),
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = gateStatusLabel,
                style = TextStyle(
                    color = gateButtonFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
            )
        }

        Spacer(GlanceModifier.height(6.dp))

        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(BraunWidgetColors.AccentDark)
                .cornerRadius(8.dp)
                .clickable(actionStartActivity<MainActivity>())
                .padding(horizontal = 8.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Cámaras",
                style = TextStyle(
                    color = BraunWidgetColors.OnAccentDark,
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
private fun LightsCard(entities: Map<String, EntityState>) {
    val lights = HaEntitiesConfig.LIGHTS
    val activeCount = lights.count { entities[it.entityId]?.state.equals("on", ignoreCase = true) }
    val rows = lights.chunked(2)

    Column(
        modifier = GlanceModifier
            .fillMaxWidth()
            .background(BraunWidgetColors.Card)
            .cornerRadius(14.dp)
            .padding(10.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "LUCES",
                style = TextStyle(
                    color = BraunWidgetColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Text(
                text = "$activeCount/${lights.size}",
                style = TextStyle(
                    color = BraunWidgetColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
            )
        }

        Spacer(GlanceModifier.height(6.dp))

        rows.forEachIndexed { rowIndex, pair ->
            if (rowIndex > 0) {
                Spacer(GlanceModifier.height(6.dp))
            }
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LightButton(
                    config = pair[0],
                    isOn = entities[pair[0].entityId]?.state.equals("on", ignoreCase = true),
                    modifier = GlanceModifier.defaultWeight(),
                )
                Spacer(GlanceModifier.width(6.dp))
                if (pair.size > 1) {
                    LightButton(
                        config = pair[1],
                        isOn = entities[pair[1].entityId]?.state.equals("on", ignoreCase = true),
                        modifier = GlanceModifier.defaultWeight(),
                    )
                } else {
                    Spacer(GlanceModifier.defaultWeight())
                }
            }
        }
    }
}

@Composable
private fun LightButton(
    config: LightEntityConfig,
    isOn: Boolean,
    modifier: GlanceModifier = GlanceModifier,
) {
    val bgColor = if (isOn) BraunWidgetColors.LightOn else BraunWidgetColors.Inset

    Box(
        modifier = modifier
            .background(bgColor)
            .cornerRadius(8.dp)
            .clickable(
                actionRunCallback<ToggleLightAction>(
                    actionParametersOf(HaWidgetActionKeys.ENTITY_ID to config.entityId),
                ),
            )
            .padding(horizontal = 8.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = config.label,
            style = TextStyle(
                color = BraunWidgetColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = if (isOn) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            maxLines = 1,
        )
    }
}

private fun formatUpdatedTime(updatedAtMillis: Long): String {
    if (updatedAtMillis <= 0L) return "--:--"
    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return formatter.format(Date(updatedAtMillis))
}

private fun formatPower(power: EntityState?): String {
    val value = power?.state?.toDoubleOrNull() ?: return "-- W"
    val unit = power.attributes["unit_of_measurement"]?.trim().orEmpty()
    return when {
        unit.equals("kW", ignoreCase = true) -> String.format(Locale.US, "%.2f kW", value)
        value >= 1000.0 -> String.format(Locale.US, "%.2f kW", value / 1000.0)
        else -> "${value.roundToInt()} W"
    }
}

private fun formatMetric(
    entity: EntityState?,
    fallbackUnit: String,
    decimals: Int,
): String {
    val value = entity?.state?.toDoubleOrNull() ?: return "-- $fallbackUnit"
    val unit = entity.attributes["unit_of_measurement"]?.trim().takeIf { !it.isNullOrEmpty() } ?: fallbackUnit
    val formatted = if (decimals <= 0) {
        value.roundToInt().toString()
    } else {
        String.format(Locale.US, "%.${decimals}f", value)
    }
    return "$formatted $unit"
}

private fun translateWeatherCondition(rawCondition: String?): String {
    return when (rawCondition?.lowercase()) {
        "sunny" -> "Despejado"
        "clear-night" -> "Noche despejada"
        "partlycloudy" -> "Parc. nublado"
        "cloudy" -> "Nublado"
        "rainy" -> "Lluvia"
        "pouring" -> "Lluvia intensa"
        "lightning", "lightning-rainy" -> "Tormenta"
        "fog" -> "Niebla"
        "windy", "windy-variant" -> "Viento"
        "snowy", "snowy-rainy" -> "Nieve"
        "hail" -> "Granizo"
        null, "", "unavailable", "unknown" -> "Sin datos"
        else -> rawCondition.replaceFirstChar { it.uppercase() }
    }
}
