package com.pico.spike.windows

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch

class SpikeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Hub.log("APP", "Application.onCreate pid=${android.os.Process.myPid()}")
        launch(::mainApp)
    }
}
