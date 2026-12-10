package cl.hauslink.hawidget.realtime

import android.app.KeyguardManager
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import cl.hauslink.hawidget.widget.HaDashboardWidgetReceiver
import cl.hauslink.hawidget.worker.HaSyncWorker
import java.util.concurrent.atomic.AtomicBoolean

class ScreenStateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext

        when (action) {
            Intent.ACTION_USER_PRESENT -> {
                if (hasActiveWidgets(appContext)) {
                    HaRealtimeService.startIfUnlocked(appContext, forceSync = true)
                }
            }
            Intent.ACTION_SCREEN_ON -> {
                if (isScreenUnlocked(appContext) && hasActiveWidgets(appContext)) {
                    HaRealtimeService.startIfUnlocked(appContext, forceSync = true)
                }
            }
            Intent.ACTION_SCREEN_OFF -> {
                HaRealtimeService.stop(appContext)
            }
        }
    }

    companion object {
        private val registered = AtomicBoolean(false)
        private val instance = ScreenStateReceiver()

        fun register(context: Context) {
            val appContext = context.applicationContext
            if (!registered.compareAndSet(false, true)) return

            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            val result = runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    instance,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
            }
            if (result.isFailure) {
                registered.set(false)
            }
        }

        fun unregister(context: Context) {
            if (!registered.compareAndSet(true, false)) return
            runCatching {
                context.applicationContext.unregisterReceiver(instance)
            }
        }

        fun isScreenUnlocked(context: Context): Boolean {
            val appContext = context.applicationContext
            val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val keyguardManager = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val isInteractive = powerManager?.isInteractive ?: false
            val isLocked = keyguardManager?.isKeyguardLocked ?: true
            return isInteractive && !isLocked
        }

        fun hasActiveWidgets(context: Context): Boolean {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(
                ComponentName(appContext, HaDashboardWidgetReceiver::class.java),
            )
            return ids.isNotEmpty()
        }
    }
}

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appContext = context.applicationContext
        if (!ScreenStateReceiver.hasActiveWidgets(appContext)) return

        ScreenStateReceiver.register(appContext)
        HaSyncWorker.schedulePeriodic(appContext)
        HaSyncWorker.triggerNow(appContext)
        HaRealtimeService.startIfUnlocked(appContext, forceSync = true)
    }
}
