package cl.hauslink.hawidget.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import cl.hauslink.hawidget.worker.HaSyncWorker

class HaDashboardWidgetReceiver : GlanceAppWidgetReceiver() {

    override val glanceAppWidget: GlanceAppWidget = HaDashboardWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val appContext = context.applicationContext
        HaSyncWorker.schedulePeriodic(appContext)
        HaSyncWorker.enqueueImmediateSync(appContext)
    }
}
