package com.medcabine.app.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.medcabine.app.data.local.MedCabineDatabase
import kotlinx.coroutines.flow.Flow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationHistoryFilterBoundaryBatchTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    private val repository = OperationRepository(
        database = database,
        operationDao = database.operationDao(),
        productDao = database.productDao()
    )

    @After
    fun closeDatabase() = database.close()

    @Test
    fun rejectsBlankWorkspace() {
        assertRejected(OperationHistoryFilter(), " ")
    }

    @Test
    fun rejectsZeroPageSize() {
        assertRejected(OperationHistoryFilter(limit = 0))
    }

    @Test
    fun rejectsNegativePageSize() {
        assertRejected(OperationHistoryFilter(limit = -1))
    }

    @Test
    fun rejectsPageSizeAboveOneHundred() {
        assertRejected(OperationHistoryFilter(limit = 101))
    }

    @Test
    fun rejectsNegativeOffset() {
        assertRejected(OperationHistoryFilter(offset = -1))
    }

    @Test
    fun rejectsSearchLongerThanOneHundredCharacters() {
        assertRejected(OperationHistoryFilter(search = "s".repeat(101)))
    }

    @Test
    fun rejectsEndDateEarlierThanStartDate() {
        assertRejected(OperationHistoryFilter(fromInclusive = 200L, toExclusive = 199L))
    }

    @Test
    fun acceptsMinimumPageSize() {
        assertAccepted(OperationHistoryFilter(limit = 1))
    }

    @Test
    fun acceptsMaximumPageSize() {
        assertAccepted(OperationHistoryFilter(limit = 100))
    }

    @Test
    fun acceptsEqualDateBoundaries() {
        assertAccepted(OperationHistoryFilter(fromInclusive = 200L, toExclusive = 200L))
    }

    private fun assertRejected(filter: OperationHistoryFilter, workspace: String = WORKSPACE) {
        assertFalse(runCatching { repository.observeHistory(workspace, filter) }.isSuccess)
    }

    private fun assertAccepted(filter: OperationHistoryFilter) {
        assertTrue(runCatching { repository.observeHistory(WORKSPACE, filter) }.isSuccess)
    }

    private companion object {
        const val WORKSPACE = "history-filter-contract"
    }
}
