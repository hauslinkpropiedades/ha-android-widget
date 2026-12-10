package cl.hauslink.hawidget.data

data class LightEntityConfig(
    val entityId: String,
    val label: String,
)

data class TemperatureSensorConfig(
    val entityId: String,
    val shortLabel: String,
)

data class ResolvedTemperatureSensor(
    val entityId: String,
    val shortLabel: String,
    val temperature: Double?,
)

data class CameraPtzConfig(
    val up: String,
    val down: String,
    val left: String,
    val right: String,
)

data class CameraEntityConfig(
    val id: String,
    val thumbId: String,
    val sdId: String,
    val hdId: String,
    val name: String,
    val ptz: CameraPtzConfig? = null,
)

data class ClimateSlotConfig(
    val key: String,
    val fallbackEntityId: String,
    val label: String,
    val tokens: List<String>,
)

data class ResolvedClimateUnit(
    val key: String,
    val entityId: String,
    val label: String,
    val exists: Boolean,
    val mode: String,
    val isOn: Boolean,
    val currentTemp: Double?,
    val targetTemp: Double?,
    val minTemp: Double,
    val maxTemp: Double,
    val step: Double,
    val fanMode: String,
)

object HaEntitiesConfig {
    const val WEATHER = "weather.casa"
    const val WEATHER_FALLBACK_KEY = "weather.__auto__"

    const val CLIMATE_ZONE_ALL = "all"

    val CLIMATE_SLOTS = listOf(
        ClimateSlotConfig(
            key = "kito",
            fallbackEntityId = "climate.150633096362223_climate",
            label = "Kito",
            tokens = listOf("kito", "150633096362223"),
        ),
        ClimateSlotConfig(
            key = "living",
            fallbackEntityId = "climate.150633096351422_climate",
            label = "Living",
            tokens = listOf("living", "sala", "150633096351422"),
        ),
        ClimateSlotConfig(
            key = "matrim",
            fallbackEntityId = "climate.150633096351388_climate",
            label = "Matrim",
            tokens = listOf("matrim", "principal", "master", "150633096351388"),
        ),
        ClimateSlotConfig(
            key = "angeles",
            fallbackEntityId = "climate.150633096351406_climate",
            label = "Ángeles",
            tokens = listOf("angel", "angeles", "ángeles", "150633096351406"),
        ),
        ClimateSlotConfig(
            key = "pasillo",
            fallbackEntityId = "climate.151732607976063_climate",
            label = "Pasillo",
            tokens = listOf("pasillo", "comedor", "151732607976063"),
        ),
    )

    const val GATE_SENSOR = "binary_sensor.porton_parcela_estado_porton_parcela"
    const val GATE_SWITCH = "switch.porton_parcela_porton_parcela"

    const val POWER_WATTS = "sensor.pasillo_disyuntor_inteligente_tipo_riel_potencia_disyuntor"
    const val POWER_VOLTAGE = "sensor.pasillo_disyuntor_inteligente_tipo_riel_voltaje_disyuntor"
    const val POWER_CURRENT = "sensor.pasillo_disyuntor_inteligente_tipo_riel_corriente_disyuntor"
    const val CURRENT_ALERT_THRESHOLD = "input_number.umbral_exceso_amperes"
    const val DEFAULT_CURRENT_ALERT_AMPS = 34.0

    val LIGHTS: List<LightEntityConfig> = listOf(
        LightEntityConfig(
            entityId = "switch.luces_estacionamiento_luces_estacionamiento",
            label = "luces estacionamiento",
        ),
        LightEntityConfig(
            entityId = "switch.luces_frontis_y_living_luz_frontis_1",
            label = "frontis",
        ),
        LightEntityConfig(
            entityId = "switch.luces_frontis_y_living_luz_frontis_2",
            label = "focos",
        ),
        LightEntityConfig(
            entityId = "switch.luces_frontis_y_living_luz_living",
            label = "colgante",
        ),
    )

    val LIGHT_ENTITY_IDS: List<String> = LIGHTS.map { it.entityId }

    private val LIGHT_LABELS_BY_ID: Map<String, String> = LIGHTS.associate { it.entityId to it.label }

    val TEMPERATURE_SENSORS: List<TemperatureSensorConfig> = listOf(
        TemperatureSensorConfig(
            entityId = "sensor.tuya_living_temperature",
            shortLabel = "Living",
        ),
        TemperatureSensorConfig(
            entityId = "sensor.tuya_cocina_temperature",
            shortLabel = "Cocina",
        ),
        TemperatureSensorConfig(
            entityId = "sensor.tuya_matrimonial_temperature",
            shortLabel = "Matrim",
        ),
        TemperatureSensorConfig(
            entityId = "sensor.tuya_angeles_temperature",
            shortLabel = "Ángeles",
        ),
        TemperatureSensorConfig(
            entityId = "sensor.tuya_kito_temperature",
            shortLabel = "Kito",
        ),
    )

    val CAMERAS: List<CameraEntityConfig> = listOf(
        CameraEntityConfig(
            id = "camera.cocina_camara_cocina",
            thumbId = "camera.cocina_camara_cocina",
            sdId = "camera.cocina_camara_cocina",
            hdId = "camera.cocina_hd",
            name = "Cocina",
            ptz = CameraPtzConfig(
                up = "button.cocina_camara_cocina_ptz_arriba",
                down = "button.cocina_camara_cocina_ptz_abajo",
                left = "button.cocina_camara_cocina_ptz_izquierda",
                right = "button.cocina_camara_cocina_ptz_derecha",
            ),
        ),
        CameraEntityConfig(
            id = "camera.pasillo_camara_pasillo",
            thumbId = "camera.pasillo_camara_pasillo",
            sdId = "camera.pasillo_camara_pasillo",
            hdId = "camera.pasillo_hd",
            name = "Pasillo",
            ptz = CameraPtzConfig(
                up = "button.pasillo_camara_pasillo_ptz_arriba",
                down = "button.pasillo_camara_pasillo_ptz_abajo",
                left = "button.pasillo_camara_pasillo_ptz_izquierda",
                right = "button.pasillo_camara_pasillo_ptz_derecha",
            ),
        ),
        CameraEntityConfig(
            id = "camera.exterior_atras_y_estacionamiento",
            thumbId = "camera.exterior_atras_y_estacionamiento",
            sdId = "camera.exterior_atras_y_estacionamiento",
            hdId = "camera.exterior_ch1_hd",
            name = "Atrás / Estac.",
            ptz = CameraPtzConfig(
                up = "button.exterior_atras_y_estacionamiento_ptz_arriba",
                down = "button.exterior_atras_y_estacionamiento_ptz_abajo",
                left = "button.exterior_atras_y_estacionamiento_ptz_izquierda",
                right = "button.exterior_atras_y_estacionamiento_ptz_derecha",
            ),
        ),
        CameraEntityConfig(
            id = "camera.exterior_estacionamiento_ch2",
            thumbId = "camera.exterior_estacionamiento_ch2",
            sdId = "camera.exterior_estacionamiento_ch2_sd",
            hdId = "camera.exterior_estacionamiento_ch2",
            name = "Estacionamiento",
            ptz = null,
        ),
    )

    val TRACKED_ENTITY_IDS: Set<String> = buildSet {
        add(WEATHER)
        CLIMATE_SLOTS.forEach { add(it.fallbackEntityId) }
        add(GATE_SENSOR)
        add(GATE_SWITCH)
        add(POWER_WATTS)
        add(POWER_VOLTAGE)
        add(POWER_CURRENT)
        add(CURRENT_ALERT_THRESHOLD)
        LIGHT_ENTITY_IDS.forEach { add(it) }
        TEMPERATURE_SENSORS.forEach { add(it.entityId) }
    }

    val REALTIME_ENTITY_IDS: Set<String> = buildSet {
        add(POWER_WATTS)
        add(POWER_VOLTAGE)
        add(POWER_CURRENT)
        TEMPERATURE_SENSORS.forEach { add(it.entityId) }
        LIGHT_ENTITY_IDS.forEach { add(it) }
        add(GATE_SENSOR)
        add(GATE_SWITCH)
    }

    private val CLIMATE_ALLOWED_ATTRS = setOf(
        "friendly_name",
        "current_temperature",
        "temperature",
        "min_temp",
        "max_temp",
        "target_temp_step",
        "fan_mode",
        "hvac_modes",
        "fan_modes",
    )

    fun filterTrackedStates(allStates: List<EntityState>): Map<String, EntityState> {
        val filtered = mutableMapOf<String, EntityState>()
        var fallbackWeather: EntityState? = null

        allStates.forEach { entity ->
            when {
                entity.entityId in TRACKED_ENTITY_IDS -> {
                    filtered[entity.entityId] = trimEntityIfClimate(entity)
                }
                isNonAnwoClimate(entity) -> {
                    filtered[entity.entityId] = trimEntityIfClimate(entity)
                }
                fallbackWeather == null && entity.entityId.startsWith("weather.") -> {
                    fallbackWeather = entity
                }
            }
        }

        if (!filtered.containsKey(WEATHER)) {
            fallbackWeather?.let { weatherEntity ->
                filtered[WEATHER_FALLBACK_KEY] = weatherEntity
            }
        }
        return filtered
    }

    private fun trimEntityIfClimate(entity: EntityState): EntityState {
        if (!entity.entityId.startsWith("climate.")) return entity
        val trimmedAttrs = entity.attributes.filterKeys { it in CLIMATE_ALLOWED_ATTRS }
        return entity.copy(attributes = trimmedAttrs)
    }

    fun resolveLightLabel(entityId: String): String =
        LIGHT_LABELS_BY_ID[entityId] ?: entityId.substringAfter('.', entityId)

    fun resolveTemperatureSensors(entities: Map<String, EntityState>): List<ResolvedTemperatureSensor> {
        return TEMPERATURE_SENSORS.map { sensor ->
            val rawState = entities[sensor.entityId]?.state?.trim()?.lowercase().orEmpty()
            val isValid = rawState.isNotBlank() &&
                rawState != "unavailable" &&
                rawState != "unknown" &&
                rawState != "none"
            val temp = if (isValid) rawState.toDoubleOrNull() else null
            ResolvedTemperatureSensor(
                entityId = sensor.entityId,
                shortLabel = sensor.shortLabel,
                temperature = temp,
            )
        }
    }

    fun isNonAnwoClimate(entity: EntityState): Boolean {
        if (!entity.entityId.startsWith("climate.")) return false
        val idLower = entity.entityId.lowercase()
        val nameLower = entity.attributes["friendly_name"]?.lowercase().orEmpty()
        return !idLower.contains("anwo") && !nameLower.contains("anwo")
    }

    fun resolveMideaUnits(entities: Map<String, EntityState>): List<ResolvedClimateUnit> {
        val discovered = entities.values
            .filter { isNonAnwoClimate(it) }
            .sortedBy { it.entityId }

        val assignedBySlot = mutableMapOf<Int, Pair<EntityState, String>>()
        val claimedIds = mutableSetOf<String>()

        // Pass 1: exact fallback match or token match
        CLIMATE_SLOTS.forEachIndexed { idx, slot ->
            val exact = discovered.firstOrNull { ent ->
                ent.entityId !in claimedIds && ent.entityId == slot.fallbackEntityId
            }
            if (exact != null) {
                claimedIds.add(exact.entityId)
                assignedBySlot[idx] = exact to slot.label
                return@forEachIndexed
            }

            val tokenMatch = discovered.firstOrNull { ent ->
                if (ent.entityId in claimedIds) return@firstOrNull false
                val haystack = "${ent.entityId} ${ent.attributes["friendly_name"].orEmpty()}".lowercase()
                slot.tokens.any { token -> haystack.contains(token) }
            }
            if (tokenMatch != null) {
                claimedIds.add(tokenMatch.entityId)
                assignedBySlot[idx] = tokenMatch to slot.label
            }
        }

        // Pass 2: assign remaining unclaimed climate.* entities into remaining slots
        val remaining = discovered.filter { it.entityId !in claimedIds }
        var remIdx = 0
        CLIMATE_SLOTS.forEachIndexed { idx, slot ->
            if (idx !in assignedBySlot && remIdx < remaining.size) {
                val ent = remaining[remIdx++]
                claimedIds.add(ent.entityId)
                val cleanedLabel = cleanClimateLabel(ent.attributes["friendly_name"], slot.label)
                assignedBySlot[idx] = ent to cleanedLabel
            }
        }

        // Pass 3: build resolved unit descriptors
        return CLIMATE_SLOTS.mapIndexed { idx, slot ->
            val assigned = assignedBySlot[idx]
            val ent = assigned?.first
            val rawState = ent?.state?.lowercase().orEmpty()
            val exists = ent != null && rawState.isNotBlank() && rawState != "unavailable" && rawState != "unknown"
            val mode = if (ent != null && rawState.isNotBlank()) rawState else "off"
            val isOn = exists && mode != "off"
            val currentTemp = ent?.attributes?.get("current_temperature")?.toDoubleOrNull()
            val targetTemp = ent?.attributes?.get("temperature")?.toDoubleOrNull()
            val minTemp = ent?.attributes?.get("min_temp")?.toDoubleOrNull() ?: 16.0
            val maxTemp = ent?.attributes?.get("max_temp")?.toDoubleOrNull() ?: 30.0
            val rawStep = ent?.attributes?.get("target_temp_step")?.toDoubleOrNull() ?: 0.5
            val step = if (rawStep > 0.0) rawStep else 0.5
            val fanMode = ent?.attributes?.get("fan_mode")?.lowercase()?.takeIf { it.isNotBlank() } ?: "auto"

            ResolvedClimateUnit(
                key = slot.key,
                entityId = ent?.entityId ?: slot.fallbackEntityId,
                label = assigned?.second ?: slot.label,
                exists = exists,
                mode = mode,
                isOn = isOn,
                currentTemp = currentTemp,
                targetTemp = targetTemp,
                minTemp = minTemp,
                maxTemp = maxTemp,
                step = step,
                fanMode = fanMode,
            )
        }
    }

    private fun cleanClimateLabel(friendlyName: String?, fallbackLabel: String): String {
        if (friendlyName.isNullOrBlank()) return fallbackLabel
        val cleaned = friendlyName
            .trim()
            .replace(Regex("^(?:aire\\s+acondicionado|aire|midea|ac|clima|dormitorio|dorm\\.?)\\s*[:·-]?\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.ifEmpty { fallbackLabel }
    }
}
