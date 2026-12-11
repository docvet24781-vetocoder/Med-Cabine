package com.medcabine.app.data.local

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.MainActivity
import com.medcabine.app.MedCabineApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseSessionControllerTest {
    @Test
    fun activityRecreationReusesTheSameDatabaseSessionAndRepositoryGraph() {
        val application = ApplicationProvider.getApplicationContext<MedCabineApplication>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)

        try {
            val first = application.databaseSessionController.currentSession()
            val firstDatabase = first.database
            val firstWorkspaceRepository = first.workspaceRepository
            val firstCatalogueRepository = first.catalogueRepository
            val firstOperationRepository = first.operationRepository
            val firstDashboardRepository = first.dashboardRepository

            scenario.recreate()

            val afterRecreation = application.databaseSessionController.currentSession()
            assertSame(first, afterRecreation)
            assertSame(firstDatabase, afterRecreation.database)
            assertSame(firstWorkspaceRepository, afterRecreation.workspaceRepository)
            assertSame(firstCatalogueRepository, afterRecreation.catalogueRepository)
            assertSame(firstOperationRepository, afterRecreation.operationRepository)
            assertSame(firstDashboardRepository, afterRecreation.dashboardRepository)
            assertEquals(1L, afterRecreation.generation)
        } finally {
            scenario.close()
        }
    }
}
