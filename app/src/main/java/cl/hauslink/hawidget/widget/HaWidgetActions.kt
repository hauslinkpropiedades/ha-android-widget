package cl.hauslink.hawidget.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.SettingsStore
import cl.hauslink.hawidget.data.WidgetStateStore
import cl.hauslink.hawidget.worker.HaSyncWorker
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

object HaWidgetActionKeys {
    val ENTITY_ID = ActionParameters.Key<String>("entity_id")
    val TEMP_DELTA = ActionParameters.Key<Int>("temp_delta")
}

private fun entityPayload(entityId: String): String =
    buildJsonObject {
        put("entity_id", entityId)
    }.toString()

class ToggleLightAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val entityId = parameters[HaWidgetActionKeys.ENTITY_ID] ?: return
        val domain = entityId.substringBefore('.', "switch")
        val client = HaApiClient(SettingsStore(context.applicationContext))
        val result = client.callService(
            domain = domain,
            service = "toggle",
            payloadJson = entityPayload(entityId),
        )
        if (result.isSuccess) {
            delay(350L)
        }
        HaSyncWorker.syncNow(context.applicationContext)
    }
}

class TriggerGateAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val entityId = parameters[HaWidgetActionKeys.ENTITY_ID] ?: HaEntitiesConfig.GATE_SWITCH
        val domain = entityId.substringBefore('.', "switch")
        val client = HaApiClient(SettingsStore(context.applicationContext))
        val result = client.callService(
            domain = domain,
            service = "turn_on",
            payloadJson = entityPayload(entityId),
        )
        if (result.isSuccess) {
            delay(500L)
        }
        HaSyncWorker.syncNow(context.applicationContext)
    }
}

class ClimateToggleAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val entityId = parameters[HaWidgetActionKeys.ENTITY_ID] ?: HaEntitiesConfig.MIDEA_KITO
        val store = WidgetStateStore(appContext)
        val currentState = store.getSnapshot().entities[entityId]?.state?.lowercase().orEmpty()
        val isActive = currentState.isNotBlank() &&
            currentState != "off" &&
            currentState != "unavailable" &&
            currentState != "unknown"

        val client = HaApiClient(SettingsStore(appContext))
        val result = if (isActive) {
            client.callService(
                domain = "climate",
                service = "turn_off",
                payloadJson = entityPayload(entityId),
            )
        } else {
            val turnOnResult = client.callService(
                domain = "climate",
                service = "turn_on",
                payloadJson = entityPayload(entityId),
            )
            if (turnOnResult.isFailure) {
                val payload = buildJsonObject {
                    put("entity_id", entityId)
                    put("hvac_mode", "auto")
                }.toString()
                client.callService(
                    domain = "climate",
                    service = "set_hvac_mode",
                    payloadJson = payload,
                )
            } else {
                turnOnResult
            }
        }

        if (result.isSuccess) {
            delay(400L)
        }
        HaSyncWorker.syncNow(appContext)
    }
}

class ClimateTempDeltaAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val appContext = context.applicationContext
        val entityId = parameters[HaWidgetActionKeys.ENTITY_ID] ?: HaEntitiesConfig.MIDEA_KITO
        val delta = parameters[HaWidgetActionKeys.TEMP_DELTA] ?: return

        val store = WidgetStateStore(appContext)
        val entity = store.getSnapshot().entities[entityId]
        val currentTarget = entity?.attributes?.get("temperature")?.toDoubleOrNull()
            ?: entity?.attributes?.get("current_temperature")?.toDoubleOrNull()
            ?: 22.0
        val minTemp = entity?.attributes?.get("min_temp")?.toDoubleOrNull()?.roundToInt() ?: 16
        val maxTemp = entity?.attributes?.get("max_temp")?.toDoubleOrNull()?.roundToInt() ?: 30
        val nextTemp = (currentTarget.roundToInt() + delta).coerceIn(minTemp, maxTemp)

        val payload = buildJsonObject {
            put("entity_id", entityId)
            put("temperature", nextTemp)
        }.toString()

        val client = HaApiClient(SettingsStore(appContext))
        val result = client.callService(
            domain = "climate",
            service = "set_temperature",
            payloadJson = payload,
        )
        if (result.isSuccess) {
            delay(400L)
        }
        HaSyncWorker.syncNow(appContext)
    }
}

class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        HaSyncWorker.syncNow(context.applicationContext)
    }
}
