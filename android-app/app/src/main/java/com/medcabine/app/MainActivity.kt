package com.medcabine.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModelProvider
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
    private val presentationHost get() = (application as MedCabineApplication).sessionPresentationLifecycleHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        presentationHost.attach(this)

        val session = (application as MedCabineApplication)
            .databaseSessionController
            .currentSession()

        val viewModel = ViewModelProvider(
            this,
            WorkspaceViewModelFactory(session.workspaceRepository)
        )[WorkspaceViewModel::class.java]
        val catalogueViewModel = ViewModelProvider(
            this,
            CatalogueViewModelFactory(session.catalogueRepository)
        )[CatalogueViewModel::class.java]
        val purchaseViewModel = ViewModelProvider(
            this,
            PurchaseViewModelFactory(session.catalogueRepository, session.operationRepository)
        )[PurchaseViewModel::class.java]
        val paymentViewModel = ViewModelProvider(
            this,
            PaymentViewModelFactory(session.operationRepository)
        )[PaymentViewModel::class.java]
        val operationEntryViewModel = ViewModelProvider(
            this,
            OperationEntryViewModelFactory(session.operationRepository)
        )[OperationEntryViewModel::class.java]
        val operationHistoryViewModel = ViewModelProvider(
            this,
            OperationHistoryViewModelFactory(session.operationRepository)
        )[OperationHistoryViewModel::class.java]
        val dashboardViewModel = ViewModelProvider(
            this,
            DashboardViewModelFactory(session.dashboardRepository)
        )[DashboardViewModel::class.java]

        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides presentationHost) {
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

    override fun onDestroy() {
        presentationHost.detach(this)
        super.onDestroy()
    }
}
