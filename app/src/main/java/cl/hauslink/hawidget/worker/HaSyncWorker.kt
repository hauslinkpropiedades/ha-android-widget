package cl.hauslink.hawidget.worker

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import cl.hauslink.hawidget.data.EntityState
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.HaEntitiesConfig
import cl.hauslink.hawidget.data.SettingsStore
import cl.hauslink.hawidget.data.WidgetStateStore
import cl.hauslink.hawidget.widget.HaDashboardWidget
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class HaSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val syncResult = syncNow(applicationContext)
        return syncResult.fold(
            onSuccess = { Result.success() },
            onFailure = { error ->
                if (error is IllegalStateException || runAttemptCount >= 2) {
                    Result.success()
                } else {
                    Result.retry()
                }
            },
        )
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK = "ha_widget_periodic_sync"
        const val UNIQUE_IMMEDIATE_WORK = "ha_widget_immediate_sync"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<HaSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.DEFAULT_BACKOFF_DELAY_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun triggerNow(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<HaSyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_IMMEDIATE_WORK,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_PERIODIC_WORK)
        }

        suspend fun syncNow(context: Context): kotlin.Result<Unit> {
            val appContext = context.applicationContext
            val settingsStore = SettingsStore(appContext)
            val haApiClient = HaApiClient(settingsStore)
            val widgetStateStore = WidgetStateStore(appContext)

            return try {
                val statesResult = haApiClient.getStates()
                statesResult.fold(
                    onSuccess = { allStates ->
                        val filtered = mutableMapOf<String, EntityState>()
                        var fallbackWeather: EntityState? = null

                        allStates.forEach { entity ->
                            when {
                                entity.entityId in HaEntitiesConfig.TRACKED_ENTITY_IDS -> {
                                    filtered[entity.entityId] = trimEntityIfClimate(entity)
                                }
                                HaEntitiesConfig.isNonAnwoClimate(entity) -> {
                                    filtered[entity.entityId] = trimEntityIfClimate(entity)
                                }
                                fallbackWeather == null && entity.entityId.startsWith("weather.") -> {
                                    fallbackWeather = entity
                                }
                            }
                        }

                        if (!filtered.containsKey(HaEntitiesConfig.WEATHER)) {
                            fallbackWeather?.let { weatherEntity ->
                                filtered[HaEntitiesConfig.WEATHER_FALLBACK_KEY] = weatherEntity
                            }
                        }

                        val channel = haApiClient.lastChannel ?: HaApiClient.CHANNEL_LOCAL
                        widgetStateStore.saveSuccess(
                            entities = filtered,
                            connectionType = channel,
                        )
                        HaDashboardWidget().updateAll(appContext)
                        kotlin.Result.success(Unit)
                    },
                    onFailure = { error ->
                        widgetStateStore.saveError(error.message)
                        HaDashboardWidget().updateAll(appContext)
                        kotlin.Result.failure(error)
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                widgetStateStore.saveError(e.message)
                runCatching { HaDashboardWidget().updateAll(appContext) }
                kotlin.Result.failure(e)
            }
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

        private fun trimEntityIfClimate(entity: EntityState): EntityState {
            if (!entity.entityId.startsWith("climate.")) return entity
            val trimmedAttrs = entity.attributes.filterKeys { it in CLIMATE_ALLOWED_ATTRS }
            return entity.copy(attributes = trimmedAttrs)
        }
    }
}
