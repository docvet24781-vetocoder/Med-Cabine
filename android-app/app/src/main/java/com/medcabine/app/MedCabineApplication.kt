package com.medcabine.app

import android.app.Application
import com.medcabine.app.data.local.DatabaseSessionController

class MedCabineApplication : Application() {
    val databaseSessionController: DatabaseSessionController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DatabaseSessionController(applicationContext)
    }
}
