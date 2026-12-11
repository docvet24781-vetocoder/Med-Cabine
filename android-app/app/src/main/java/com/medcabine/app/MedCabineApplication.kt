package com.medcabine.app

import android.app.Application
import com.medcabine.app.data.local.DatabaseSessionController
import com.medcabine.app.ui.SessionPresentationLifecycleHost

class MedCabineApplication : Application() {
    val databaseSessionController: DatabaseSessionController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DatabaseSessionController(applicationContext)
    }
    val sessionPresentationLifecycleHost: SessionPresentationLifecycleHost by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SessionPresentationLifecycleHost()
    }
}
