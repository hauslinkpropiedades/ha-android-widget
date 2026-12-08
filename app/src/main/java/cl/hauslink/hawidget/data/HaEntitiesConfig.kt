package cl.hauslink.hawidget.data

data class LightEntityConfig(
    val entityId: String,
    val label: String,
)

data class ClimateEntityConfig(
    val entityId: String,
    val label: String,
)

object HaEntitiesConfig {
    const val WEATHER = "weather.casa"

    const val MIDEA_KITO = "climate.150633096223053_climate"
    val CLIMATES = listOf(
        ClimateEntityConfig(
            entityId = MIDEA_KITO,
            label = "Midea Kito",
        ),
    )

    const val GATE_SENSOR = "binary_sensor.porton_parcela_estado_porton_parcela"
    const val GATE_SWITCH = "switch.porton_parcela_porton_parcela"

    const val POWER_WATTS = "sensor.pasillo_disyuntor_inteligente_tipo_riel_potencia_disyuntor"
    const val POWER_VOLTAGE = "sensor.pasillo_disyuntor_inteligente_tipo_riel_voltaje_disyuntor"
    const val POWER_CURRENT = "sensor.pasillo_disyuntor_inteligente_tipo_riel_corriente_disyuntor"
    const val DIN_ENERGY_AUTO_KEY = "sensor.__din_energy_auto__"

    val LIGHTS = listOf(
        LightEntityConfig(
            entityId = "switch.luces_estacionamiento_luces_estacionamiento",
            label = "Estacionamiento",
        ),
        LightEntityConfig(
            entityId = "switch.luces_frontis_y_living_luz_frontis_1",
            label = "Frontis 1",
        ),
        LightEntityConfig(
            entityId = "switch.luces_frontis_y_living_luz_frontis_2",
            label = "Frontis 2",
        ),
        LightEntityConfig(
            entityId = "switch.luces_frontis_y_living_luz_living",
            label = "Living",
        ),
    )

    val TRACKED_ENTITY_IDS: Set<String> = buildSet {
        add(WEATHER)
        CLIMATES.forEach { add(it.entityId) }
        add(GATE_SENSOR)
        add(GATE_SWITCH)
        add(POWER_WATTS)
        add(POWER_VOLTAGE)
        add(POWER_CURRENT)
        LIGHTS.forEach { add(it.entityId) }
    }
}
