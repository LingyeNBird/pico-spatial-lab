package com.pico.spike.draw.platform

import android.app.Application
import com.pico.spike.draw.mainApp
import com.pico.spatial.ui.foundation.dsl.launch

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}
