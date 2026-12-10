package cl.hauslink.hawidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import cl.hauslink.hawidget.realtime.HaRealtimeService
import cl.hauslink.hawidget.realtime.ScreenStateReceiver
import cl.hauslink.hawidget.worker.HaSyncWorker

class HaDashboardWidgetReceiver : GlanceAppWidgetReceiver() {

    override val glanceAppWidget: GlanceAppWidget = HaDashboardWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val appContext = context.applicationContext
        ScreenStateReceiver.register(appContext)
        HaSyncWorker.schedulePeriodic(appContext)
        HaSyncWorker.triggerNow(appContext)
        HaRealtimeService.startIfUnlocked(appContext, forceSync = false)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        val appContext = context.applicationContext
        ScreenStateReceiver.register(appContext)
        HaSyncWorker.schedulePeriodic(appContext)
        HaSyncWorker.triggerNow(appContext)
        HaRealtimeService.startIfUnlocked(appContext, forceSync = false)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        val appContext = context.applicationContext
        HaSyncWorker.cancelPeriodic(appContext)
        HaRealtimeService.stop(appContext)
        ScreenStateReceiver.unregister(appContext)
    }
}
