package com.continuum.android

import android.app.Application
import android.content.Context
import com.continuum.android.session.ContinuumSessionController

class ContinuumApplication : Application() {
    val controller: ContinuumSessionController by lazy {
        ContinuumSessionController(this)
    }

    companion object {
        fun getController(context: Context): ContinuumSessionController {
            return (context.applicationContext as ContinuumApplication).controller
        }
    }
}
