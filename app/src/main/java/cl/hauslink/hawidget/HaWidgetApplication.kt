package cl.hauslink.hawidget

import android.app.Application
import cl.hauslink.hawidget.realtime.ScreenStateReceiver

class HaWidgetApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        ScreenStateReceiver.register(this)
    }
}
