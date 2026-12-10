package com.medcabine.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import com.medcabine.app.data.DashboardRepository
import com.medcabine.app.data.CatalogueRepository
import com.medcabine.app.data.OperationRepository
import com.medcabine.app.data.WorkspaceRepository
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.ui.DashboardViewModel
import com.medcabine.app.ui.DashboardViewModelFactory
import com.medcabine.app.ui.CatalogueViewModel
import com.medcabine.app.ui.CatalogueViewModelFactory
import com.medcabine.app.ui.MedCabineApp
import com.medcabine.app.ui.PurchaseViewModel
import com.medcabine.app.ui.PurchaseViewModelFactory
import com.medcabine.app.ui.PaymentViewModel
import com.medcabine.app.ui.PaymentViewModelFactory
import com.medcabine.app.ui.OperationEntryViewModel
import com.medcabine.app.ui.OperationEntryViewModelFactory
import com.medcabine.app.ui.OperationHistoryViewModel
import com.medcabine.app.ui.OperationHistoryViewModelFactory
import com.medcabine.app.ui.WorkspaceViewModel
import com.medcabine.app.ui.WorkspaceViewModelFactory
import com.medcabine.app.ui.theme.MedCabineTheme

class MainActivity : ComponentActivity() {
    private val database by lazy {
        Room.databaseBuilder(
            applicationContext,
            MedCabineDatabase::class.java,
            "med-cabine.db"
        )
            .addMigrations(
                MedCabineDatabase.MIGRATION_1_2,
                MedCabineDatabase.MIGRATION_2_3,
                MedCabineDatabase.MIGRATION_3_4,
                MedCabineDatabase.MIGRATION_4_5,
                MedCabineDatabase.MIGRATION_5_6,
                MedCabineDatabase.MIGRATION_6_7
            )
            .build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = WorkspaceRepository(database.workspaceDao())
        val viewModel = ViewModelProvider(
            this,
            WorkspaceViewModelFactory(repository)
        )[WorkspaceViewModel::class.java]
        val catalogueRepository = CatalogueRepository(
            database = database,
            productDao = database.productDao(),
            productCodeDao = database.productCodeDao()
        )
        val catalogueViewModel = ViewModelProvider(
            this,
            CatalogueViewModelFactory(catalogueRepository)
        )[CatalogueViewModel::class.java]
        val operationRepository = OperationRepository(
            database = database,
            operationDao = database.operationDao(),
            productDao = database.productDao()
        )
        val purchaseViewModel = ViewModelProvider(
            this,
            PurchaseViewModelFactory(catalogueRepository, operationRepository)
        )[PurchaseViewModel::class.java]

        val paymentViewModel = ViewModelProvider(this, PaymentViewModelFactory(operationRepository))[PaymentViewModel::class.java]
        val operationEntryViewModel = ViewModelProvider(this, OperationEntryViewModelFactory(operationRepository))[OperationEntryViewModel::class.java]
        val operationHistoryViewModel = ViewModelProvider(this, OperationHistoryViewModelFactory(operationRepository))[OperationHistoryViewModel::class.java]
        val dashboardViewModel = ViewModelProvider(this, DashboardViewModelFactory(DashboardRepository(database.operationDao())))[DashboardViewModel::class.java]

        setContent {
            MedCabineTheme {
                MedCabineApp(
                    viewModel = viewModel,
                    catalogueViewModel = catalogueViewModel,
                    purchaseViewModel = purchaseViewModel,
                    paymentViewModel = paymentViewModel,
                    operationEntryViewModel = operationEntryViewModel,
                    operationHistoryViewModel = operationHistoryViewModel,
                    dashboardViewModel = dashboardViewModel
                )
            }
        }
    }
}
