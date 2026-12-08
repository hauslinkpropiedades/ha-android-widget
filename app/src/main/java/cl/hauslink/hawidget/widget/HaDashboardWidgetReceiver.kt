package cl.hauslink.hawidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import cl.hauslink.hawidget.worker.HaSyncWorker

class HaDashboardWidgetReceiver : GlanceAppWidgetReceiver() {

    override val glanceAppWidget: GlanceAppWidget = HaDashboardWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        HaSyncWorker.schedulePeriodic(context)
        HaSyncWorker.triggerNow(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        HaSyncWorker.schedulePeriodic(context)
        HaSyncWorker.triggerNow(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        HaSyncWorker.cancelPeriodic(context)
    }
}
