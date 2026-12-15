package pl.lunatv

import android.app.Application

class LunaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.init(this)
    }
}
