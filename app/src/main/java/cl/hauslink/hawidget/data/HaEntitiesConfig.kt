package cl.hauslink.hawidget.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class LightEntityConfig(
    val entityId: String,
    val label: String,
)

data class TemperatureSensorConfig(
    val entityId: String,
    val shortLabel: String,
    val keywords: List<String> = emptyList(),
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

data class MideaSilenceTargets(
    val devicePrefix: String,
    val mideaDeviceId: String?,
    val promptToneSwitchId: String,
    val screenDisplaySwitchId: String,
)

data class MideaAuxSwitches(
    val indirectWindSwitches: List<EntityState>,
    val secondaryOnSwitches: List<EntityState>,
)

data class MideaDeviceMetadata(
    val climateEntityId: String,
    val mideaDeviceId: String?,
    val siblingEntities: List<String> = emptyList(),
    val fanSpeedNumberId: String? = null,
    val indirectWindSwitchIds: List<String> = emptyList(),
    val secondarySwitchIds: List<String> = emptyList(),
) {
    val mideaDeviceIdLong: Long?
        get() = mideaDeviceId?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
}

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
    const val GATE_ACTION_DOMAIN = "switch"
    const val GATE_ACTION_SERVICE_OPEN = "turn_on"
    const val GATE_ACTION_SERVICE_CLOSE = "turn_off"
    const val GATE_ACTION_SERVICE_FALLBACK = "toggle"

    /**
     * Resolves the inverse Tuya ckmkzq switch_1 command for the current gate contact state:
     * when doorcontact_state reports open ("on"), firmware ignores switch_1=true and requires
     * switch_1=false ("turn_off") to pulse the relay; when closed ("off"), it requires "turn_on".
     */
    fun resolveGateActionService(sensorState: String?): String =
        when (sensorState?.trim()?.lowercase()) {
            "on", "open", "opening" -> GATE_ACTION_SERVICE_CLOSE
            "off", "closed" -> GATE_ACTION_SERVICE_OPEN
            else -> GATE_ACTION_SERVICE_FALLBACK
        }

    const val POWER_WATTS = "sensor.pasillo_disyuntor_inteligente_tipo_riel_potencia_disyuntor"
    const val POWER_VOLTAGE = "sensor.pasillo_disyuntor_inteligente_tipo_riel_voltaje_disyuntor"
    const val POWER_CURRENT = "sensor.pasillo_disyuntor_inteligente_tipo_riel_corriente_disyuntor"
    const val TERMO_SWITCH = "switch.disyuntor_termo_interruptor"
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
            entityId = "sensor.cocina_tdeg_cocina_temperatura",
            shortLabel = "Cocina",
            keywords = listOf("cocina"),
        ),
        TemperatureSensorConfig(
            entityId = "sensor.tdeg_dormitorio_matrimonial_temperatura",
            shortLabel = "Matrim",
            keywords = listOf("matrimonial", "matrim", "principal"),
        ),
        TemperatureSensorConfig(
            entityId = "sensor.dormitorio_angeles_tdeg_pieza_angeles_temperatura",
            shortLabel = "Ángeles",
            keywords = listOf("angeles", "ángeles"),
        ),
        TemperatureSensorConfig(
            entityId = "sensor.dormitorio_kito_tdeg_pieza_kito_temperatura",
            shortLabel = "Kito",
            keywords = listOf("kito"),
        ),
        TemperatureSensorConfig(
            entityId = "sensor.exterior_tdeg_exterior_temperatura",
            shortLabel = "Exterior",
            keywords = listOf("exterior", "patio", "afuera"),
        ),
    )

    private val TEMPERATURE_SENSOR_IDS: Set<String> = TEMPERATURE_SENSORS.map { it.entityId }.toSet()

    private val EXCLUDED_TEMPERATURE_TERMS = listOf(
        "bateria",
        "batería",
        "battery",
        "cpu",
        "processor",
        "disk",
        "gpu",
        "chip",
        "router",
        "nas",
        "inverter",
        "galaxy_tab",
        "tablet",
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
        add(TERMO_SWITCH)
        add(CURRENT_ALERT_THRESHOLD)
        LIGHT_ENTITY_IDS.forEach { add(it) }
        TEMPERATURE_SENSORS.forEach { add(it.entityId) }
    }

    val REALTIME_ENTITY_IDS: Set<String> = buildSet {
        add(POWER_WATTS)
        add(POWER_VOLTAGE)
        add(POWER_CURRENT)
        add(TERMO_SWITCH)
        add(CURRENT_ALERT_THRESHOLD)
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
        "swing_modes",
        "preset_modes",
        "prompt_tone",
        "screen_display",
        "indirect_wind",
        "midea_device_id",
        "device_id",
    )

    private val MIDEA_MIN_FAN_MODE_ORDER = listOf("1%", "silent", "quiet", "lowest", "low")

    private val MIDEA_INDIRECT_WIND_KEYWORDS = listOf(
        "indirect_wind",
        "breeze_away",
        "avoid_direct_wind",
        "wind_avoid_me",
        "breeze_mild",
    )

    private val MIDEA_SECONDARY_SUBSTRING_KEYWORDS = listOf(
        "screen_display",
        "self_clean",
        "frost_protection",
    )

    private val MIDEA_SECONDARY_TOKEN_KEYWORDS = listOf(
        "display",
        "led",
        "eco",
        "ecomaster",
        "boost",
        "turbo",
        "flash",
        "sleep",
    )

    private val MIDEA_SECONDARY_OFF_KEYWORDS = MIDEA_SECONDARY_SUBSTRING_KEYWORDS + MIDEA_SECONDARY_TOKEN_KEYWORDS

    private val MIDEA_FAN_NUMBER_KEYWORDS = listOf(
        "fan_speed_percentage",
        "fan_speed",
    )

    val MIDEA_SECONDARY_OFF_ATTRIBUTES = listOf(
        "eco_mode",
        "boost_mode",
        "sleep_mode",
        "screen_display",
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
                isMideaSilenceSwitch(entity) -> {
                    filtered[entity.entityId] = entity
                }
                isMideaIndirectWindSwitch(entity) -> {
                    filtered[entity.entityId] = entity
                }
                isMideaFanNumber(entity) -> {
                    filtered[entity.entityId] = entity
                }
                isAmbientTemperatureSensor(entity) -> {
                    filtered[entity.entityId] = entity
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

    fun trimEntityIfClimate(entity: EntityState): EntityState {
        if (!entity.entityId.startsWith("climate.")) return entity
        val trimmedAttrs = entity.attributes.filterKeys { it in CLIMATE_ALLOWED_ATTRS }
        return entity.copy(attributes = trimmedAttrs)
    }

    fun isAmbientTemperatureSensor(entity: EntityState): Boolean {
        if (entity.entityId in TEMPERATURE_SENSOR_IDS) return true
        if (!entity.entityId.startsWith("sensor.")) return false
        if (!entity.attributes["device_class"]?.equals("temperature", ignoreCase = true).let { it == true }) {
            return false
        }
        if (entity.attributes["entity_category"]?.equals("diagnostic", ignoreCase = true) == true) {
            return false
        }
        val haystack = normalizeText("${entity.entityId} ${entity.attributes["friendly_name"].orEmpty()}")
        return EXCLUDED_TEMPERATURE_TERMS.none { term -> haystack.contains(normalizeText(term)) }
    }

    fun isRealtimeTrackedEntity(entity: EntityState): Boolean {
        return entity.entityId in REALTIME_ENTITY_IDS ||
            isAmbientTemperatureSensor(entity) ||
            entity.entityId == WEATHER ||
            entity.entityId.startsWith("weather.") ||
            isNonAnwoClimate(entity) ||
            isMideaSilenceSwitch(entity)
    }

    fun resolveLightLabel(entityId: String): String =
        LIGHT_LABELS_BY_ID[entityId] ?: entityId.substringAfter('.', entityId)

    fun resolveTemperatureSensors(entities: Map<String, EntityState>): List<ResolvedTemperatureSensor> {
        val ambientCandidates = entities.values
            .filter { isAmbientTemperatureSensor(it) }
            .sortedBy { it.entityId }

        val assigned = arrayOfNulls<ResolvedTemperatureSensor>(TEMPERATURE_SENSORS.size)
        val claimedIds = mutableSetOf<String>()

        // Pass 1: exact configured entityId or keyword match among ambient temperature sensors
        TEMPERATURE_SENSORS.forEachIndexed { idx, slot ->
            val exactEntity = entities[slot.entityId]
            val exactTemp = parseTemperatureState(exactEntity?.state)
            if (exactEntity != null && exactTemp != null) {
                claimedIds.add(exactEntity.entityId)
                assigned[idx] = ResolvedTemperatureSensor(
                    entityId = exactEntity.entityId,
                    shortLabel = slot.shortLabel,
                    temperature = exactTemp,
                )
                return@forEachIndexed
            }

            val keywordMatch = ambientCandidates.firstOrNull { candidate ->
                if (candidate.entityId in claimedIds) return@firstOrNull false
                if (parseTemperatureState(candidate.state) == null) return@firstOrNull false
                val haystack = normalizeText("${candidate.entityId} ${candidate.attributes["friendly_name"].orEmpty()}")
                slot.keywords.any { kw -> haystack.contains(normalizeText(kw)) }
            }
            if (keywordMatch != null) {
                claimedIds.add(keywordMatch.entityId)
                assigned[idx] = ResolvedTemperatureSensor(
                    entityId = keywordMatch.entityId,
                    shortLabel = slot.shortLabel,
                    temperature = parseTemperatureState(keywordMatch.state),
                )
            }
        }

        // Pass 2: fill any unmatched slot with remaining valid ambient temperature sensors
        val remaining = ambientCandidates.filter { candidate ->
            candidate.entityId !in claimedIds && parseTemperatureState(candidate.state) != null
        }
        var remIdx = 0
        return TEMPERATURE_SENSORS.mapIndexed { idx, slot ->
            assigned[idx] ?: if (remIdx < remaining.size) {
                val extra = remaining[remIdx++]
                claimedIds.add(extra.entityId)
                ResolvedTemperatureSensor(
                    entityId = extra.entityId,
                    shortLabel = cleanTemperatureLabel(extra.attributes["friendly_name"], slot.shortLabel),
                    temperature = parseTemperatureState(extra.state),
                )
            } else {
                ResolvedTemperatureSensor(
                    entityId = slot.entityId,
                    shortLabel = slot.shortLabel,
                    temperature = null,
                )
            }
        }
    }

    private fun parseTemperatureState(raw: String?): Double? {
        val normalized = raw?.trim()?.lowercase().orEmpty()
        if (normalized.isBlank() ||
            normalized == "unavailable" ||
            normalized == "unknown" ||
            normalized == "none"
        ) {
            return null
        }
        return normalized.toDoubleOrNull()
    }

    private fun cleanTemperatureLabel(friendlyName: String?, fallbackLabel: String): String {
        if (friendlyName.isNullOrBlank()) return fallbackLabel
        val cleaned = friendlyName
            .trim()
            .replace(Regex("^(?:t°|temp\\.?|temperatura|temperature|sensor\\s+de)\\s*[:·-]?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:temperatura|temperature)$", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.ifEmpty { fallbackLabel }
    }

    private fun normalizeText(value: String): String =
        java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase()

    fun isNonAnwoClimate(entity: EntityState): Boolean {
        if (!entity.entityId.startsWith("climate.")) return false
        val idLower = entity.entityId.lowercase()
        val nameLower = entity.attributes["friendly_name"]?.lowercase().orEmpty()
        return !idLower.contains("anwo") && !nameLower.contains("anwo")
    }

    /** Resolves associated Midea prompt_tone and screen_display switch IDs from a climate entity ID. */
    fun resolveMideaSilenceTargets(climateEntityId: String): MideaSilenceTargets? {
        val trimmed = climateEntityId.trim()
        if (!trimmed.startsWith("climate.")) return null
        val objectId = trimmed.removePrefix("climate.")
        if (objectId.isBlank()) return null
        val prefix = objectId.removeSuffix("_climate").ifBlank { objectId }
        val numericDeviceId = prefix.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        return MideaSilenceTargets(
            devicePrefix = prefix,
            mideaDeviceId = numericDeviceId,
            promptToneSwitchId = "switch.${prefix}_prompt_tone",
            screenDisplaySwitchId = "switch.${prefix}_screen_display",
        )
    }

    /** Matches Midea AC prompt_tone and screen_display switches, excluding screen_display_alternate. */
    fun isMideaSilenceSwitch(entity: EntityState): Boolean {
        val idLower = entity.entityId.lowercase()
        return idLower.startsWith("switch.") &&
            (idLower.endsWith("_prompt_tone") || idLower.endsWith("_screen_display"))
    }

    /** Matches Midea AC indirect-wind / breeze-away switches. */
    fun isMideaIndirectWindSwitch(entity: EntityState): Boolean =
        isIndirectWindSwitchId(entity.entityId)

    /** Matches Midea AC fan speed percentage number entities. */
    fun isMideaFanNumber(entity: EntityState): Boolean =
        isFanSpeedNumberId(entity.entityId)

    fun isIndirectWindSwitchId(entityId: String): Boolean {
        val idLower = entityId.trim().lowercase()
        if (!idLower.startsWith("switch.")) return false
        val objectId = idLower.removePrefix("switch.")
        return MIDEA_INDIRECT_WIND_KEYWORDS.any { kw -> objectId.contains(kw) }
    }

    fun isFanSpeedNumberId(entityId: String): Boolean {
        val idLower = entityId.trim().lowercase()
        if (!idLower.startsWith("number.")) return false
        val objectId = idLower.removePrefix("number.")
        return objectId.contains("fan_speed") || hasTokenKeyword(objectId, MIDEA_FAN_NUMBER_KEYWORDS)
    }

    fun isSecondaryMideaSwitchId(entityId: String): Boolean {
        val idLower = entityId.trim().lowercase()
        if (!idLower.startsWith("switch.")) return false
        val objectId = idLower.removePrefix("switch.")
        if (objectId.endsWith("_screen_display_alternate") || objectId == "screen_display_alternate") {
            return false
        }
        if (isIndirectWindSwitchId(idLower)) return false
        return MIDEA_SECONDARY_SUBSTRING_KEYWORDS.any { kw -> objectId.contains(kw) } ||
            hasTokenKeyword(objectId, MIDEA_SECONDARY_TOKEN_KEYWORDS)
    }

    /** Classifies sibling entities belonging to a Midea climate device without depending on entity name prefixes. */
    fun classifyMideaDeviceMetadata(
        climateEntityId: String,
        mideaDeviceId: String?,
        siblingEntities: List<String>,
    ): MideaDeviceMetadata {
        val cleanClimateId = climateEntityId.trim()
        val cleanDeviceId = normalizeMideaDeviceId(mideaDeviceId)
        val cleanSiblings = siblingEntities
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()

        val fanSpeedNumberId = cleanSiblings
            .filter { isFanSpeedNumberId(it) }
            .minByOrNull { id ->
                val lower = id.lowercase()
                val priority = when {
                    lower.endsWith("_fan_speed") -> 0
                    lower.endsWith("_fan_speed_percentage") -> 1
                    else -> 2
                }
                "$priority:$lower"
            }

        val indirectWindSwitchIds = cleanSiblings.filter { isIndirectWindSwitchId(it) }
        val secondarySwitchIds = cleanSiblings.filter { isSecondaryMideaSwitchId(it) }

        return MideaDeviceMetadata(
            climateEntityId = cleanClimateId,
            mideaDeviceId = cleanDeviceId,
            siblingEntities = cleanSiblings,
            fanSpeedNumberId = fanSpeedNumberId,
            indirectWindSwitchIds = indirectWindSwitchIds,
            secondarySwitchIds = secondarySwitchIds,
        )
    }

    /** Fallback metadata discovery from /api/states when /api/template is unavailable. */
    fun buildFallbackMideaDeviceMetadata(
        climateEntityId: String,
        states: Map<String, EntityState>,
    ): MideaDeviceMetadata {
        val cleanClimateId = climateEntityId.trim()
        val climateAttrs = states[cleanClimateId]?.attributes.orEmpty()
        val targets = resolveMideaSilenceTargets(cleanClimateId)
        val attrDeviceId = normalizeMideaDeviceId(climateAttrs["midea_device_id"])
            ?: normalizeMideaDeviceId(climateAttrs["device_id"])
        val resolvedDeviceId = attrDeviceId ?: targets?.mideaDeviceId

        val enrichedTargets = targets?.copy(
            mideaDeviceId = resolvedDeviceId ?: targets.mideaDeviceId,
        )

        val discoveredSiblings = if (enrichedTargets != null) {
            states.values
                .asSequence()
                .map { it.entityId }
                .filter { entityId ->
                    matchesDevicePrefix(entityId, "switch", enrichedTargets) ||
                        matchesDevicePrefix(entityId, "number", enrichedTargets)
                }
                .toList()
        } else {
            emptyList()
        }

        return classifyMideaDeviceMetadata(
            climateEntityId = cleanClimateId,
            mideaDeviceId = resolvedDeviceId,
            siblingEntities = discoveredSiblings,
        )
    }

    fun normalizeMideaDeviceId(raw: String?): String? {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty() ||
            cleaned.equals("null", ignoreCase = true) ||
            cleaned.equals("none", ignoreCase = true)
        ) {
            return null
        }
        return cleaned
    }

    /** Parses a Home Assistant list attribute stored as a JSON array or comma-separated string. */
    fun parseAttributeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) {
            val parsed = runCatching {
                (Json.parseToJsonElement(trimmed) as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return trimmed.removePrefix("[").removeSuffix("]")
            .split(",")
            .map { it.trim().trim('"', '\'') }
            .filter { it.isNotEmpty() }
    }

    /** Selects the lowest supported Midea fan mode, never returning "auto". */
    fun selectMideaMinimumFanMode(climateState: EntityState?): String {
        val supported = parseAttributeStringList(climateState?.attributes?.get("fan_modes"))
            .filterNot { it.equals("auto", ignoreCase = true) }
        for (candidate in MIDEA_MIN_FAN_MODE_ORDER) {
            val match = supported.firstOrNull { it.equals(candidate, ignoreCase = true) }
            if (match != null) return match
        }
        return "low"
    }

    /** Returns the supported "off" swing mode value if the entity exposes swing_modes containing "off". */
    fun resolveSwingOffMode(climateState: EntityState?): String? {
        val supported = parseAttributeStringList(climateState?.attributes?.get("swing_modes"))
        return supported.firstOrNull { it.equals("off", ignoreCase = true) }
    }

    /** Returns the supported "none" preset mode value if the entity exposes preset_modes containing "none". */
    fun resolvePresetNoneMode(climateState: EntityState?): String? {
        val supported = parseAttributeStringList(climateState?.attributes?.get("preset_modes"))
        return supported.firstOrNull { it.equals("none", ignoreCase = true) }
    }

    /** Resolves an associated fan_speed / fan_speed_percentage number entity for a Midea climate unit. */
    fun resolveMideaFanSpeedNumberId(
        climateEntityId: String,
        states: Map<String, EntityState>,
    ): String? {
        val targets = resolveMideaSilenceTargets(climateEntityId) ?: return null
        return states.values
            .filter { entity ->
                matchesDevicePrefix(entity.entityId, "number", targets) &&
                    hasTokenKeyword(extractDeviceSuffix(entity.entityId, "number", targets), MIDEA_FAN_NUMBER_KEYWORDS)
            }
            .minByOrNull { it.entityId }
            ?.entityId
    }

    /** Resolves indirect-wind switches to turn on and active secondary switches to turn off. */
    fun resolveMideaAuxSwitches(
        climateEntityId: String,
        states: Map<String, EntityState>,
    ): MideaAuxSwitches {
        val targets = resolveMideaSilenceTargets(climateEntityId)
            ?: return MideaAuxSwitches(emptyList(), emptyList())
        val deviceSwitches = states.values
            .filter { matchesDevicePrefix(it.entityId, "switch", targets) }
            .sortedBy { it.entityId }

        val indirectSwitches = mutableListOf<EntityState>()
        val secondaryOnSwitches = mutableListOf<EntityState>()

        deviceSwitches.forEach { entity ->
            val suffix = extractDeviceSuffix(entity.entityId, "switch", targets)
            if (hasTokenKeyword(suffix, MIDEA_INDIRECT_WIND_KEYWORDS)) {
                indirectSwitches.add(entity)
            } else if (
                hasTokenKeyword(suffix, MIDEA_SECONDARY_OFF_KEYWORDS) &&
                entity.state.trim().equals("on", ignoreCase = true)
            ) {
                secondaryOnSwitches.add(entity)
            }
        }
        return MideaAuxSwitches(
            indirectWindSwitches = indirectSwitches,
            secondaryOnSwitches = secondaryOnSwitches,
        )
    }

    /** Returns true if the state map already contains any indirect-wind switch for the given climate entity. */
    fun hasCachedIndirectWindSwitch(
        climateEntityId: String,
        states: Map<String, EntityState>,
    ): Boolean = resolveMideaAuxSwitches(climateEntityId, states).indirectWindSwitches.isNotEmpty()

    private fun matchesDevicePrefix(
        entityId: String,
        domain: String,
        targets: MideaSilenceTargets,
    ): Boolean {
        val idLower = entityId.lowercase()
        val domainPrefix = "$domain."
        if (!idLower.startsWith(domainPrefix)) return false
        val objectId = idLower.removePrefix(domainPrefix)
        val prefixLower = targets.devicePrefix.lowercase()
        val numericId = targets.mideaDeviceId
        return objectId.startsWith("${prefixLower}_") ||
            (numericId != null && numericId.length >= 6 && objectId.contains(numericId))
    }

    private fun extractDeviceSuffix(
        entityId: String,
        domain: String,
        targets: MideaSilenceTargets,
    ): String {
        val objectId = entityId.lowercase().removePrefix("$domain.")
        val prefixLower = targets.devicePrefix.lowercase()
        return if (objectId.startsWith("${prefixLower}_")) {
            objectId.removePrefix("${prefixLower}_")
        } else {
            objectId
        }
    }

    private fun hasTokenKeyword(text: String, keywords: List<String>): Boolean =
        keywords.any { kw ->
            text == kw ||
                text.startsWith("${kw}_") ||
                text.endsWith("_${kw}") ||
                text.contains("_${kw}_")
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
