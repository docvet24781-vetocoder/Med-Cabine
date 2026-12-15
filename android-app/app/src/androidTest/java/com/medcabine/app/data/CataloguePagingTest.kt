package com.medcabine.app.data

import androidx.paging.PagingSource
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.medcabine.app.data.local.MedCabineDatabase
import com.medcabine.app.data.local.ProductEntity
import com.medcabine.app.data.local.WorkspaceEntity
import com.medcabine.app.data.readRows
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CataloguePagingTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        MedCabineDatabase::class.java
    ).setDriver(BundledSQLiteDriver()).allowMainThreadQueries().build()

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun roomPagingLoadsEveryProductBeyondFormerTwoHundredItemLimitWithoutDuplicates() = runBlocking {
        seedWorkspace(WORKSPACE_ID)
        val products = (0 until PRODUCT_COUNT).map { index ->
            product(
                id = "product-${index.toString().padStart(4, '0')}",
                workspaceId = WORKSPACE_ID,
                name = "Product ${(index % 17).toString().padStart(2, '0')}",
                createdAt = index.toLong()
            )
        }
        database.productDao().insertProducts(products)

        val source = database.productDao().pagingCatalogue(WORKSPACE_ID, "", false)
        val loaded = mutableListOf<ProductEntity>()
        var nextKey: Int? = null
        var first = true
        do {
            val params = if (first) {
                PagingSource.LoadParams.Refresh<Int>(key = null, loadSize = PAGE_SIZE, placeholdersEnabled = false)
            } else {
                PagingSource.LoadParams.Append<Int>(key = nextKey!!, loadSize = PAGE_SIZE, placeholdersEnabled = false)
            }
            val result = source.load(params)
            assertTrue("Expected a page, got $result", result is PagingSource.LoadResult.Page)
            val page = result as PagingSource.LoadResult.Page
            loaded += page.data
            nextKey = page.nextKey
            first = false
        } while (nextKey != null)

        assertEquals(PRODUCT_COUNT, loaded.size)
        assertEquals(PRODUCT_COUNT, loaded.map { it.id }.toSet().size)
        assertEquals(products.map { it.id }.toSet(), loaded.map { it.id }.toSet())
        assertTrue(loaded.zipWithNext().all { (left, right) ->
            val byName = left.name.compareTo(right.name, ignoreCase = true)
            byName < 0 || (byName == 0 && left.id < right.id)
        })
    }

    @Test
    fun pagingSearchAndArchiveFilterRemainWorkspaceScoped() = runBlocking {
        seedWorkspace(WORKSPACE_ID)
        seedWorkspace(OTHER_WORKSPACE_ID)
        database.productDao().insertProducts(
            listOf(
                product("active-match", WORKSPACE_ID, "Respiratory vaccine"),
                product("archived-match", WORKSPACE_ID, "Respiratory archive", true),
                product("foreign-match", OTHER_WORKSPACE_ID, "Respiratory foreign")
            )
        )

        val active = loadFirstPage(WORKSPACE_ID, "respiratory", false)
        assertEquals(listOf("active-match"), active.map { it.id })
        val withArchived = loadFirstPage(WORKSPACE_ID, "respiratory", true)
        assertEquals(setOf("active-match", "archived-match"), withArchived.map { it.id }.toSet())
        assertTrue(withArchived.none { it.id == "foreign-match" })
    }

    @Test
    fun catalogueQueryPlanUsesWorkspaceIndexesAndRevealsCaseInsensitiveSortCost() = runBlocking {
        val details = database.readRows(
            """
            EXPLAIN QUERY PLAN
            SELECT p.* FROM products AS p
            WHERE p.workspaceId = ?
              AND (? = 1 OR p.isArchived = 0)
              AND (
                ? = ''
                OR instr(lower(p.name), lower(?)) > 0
                OR instr(lower(COALESCE(p.internalCode, '')), lower(?)) > 0
                OR EXISTS (
                    SELECT 1 FROM product_codes AS pc
                    WHERE pc.workspaceId = p.workspaceId
                      AND pc.productId = p.id
                      AND instr(lower(pc.value), lower(?)) > 0
                )
              )
            ORDER BY p.isArchived ASC, p.name COLLATE NOCASE ASC, p.id ASC
            """.trimIndent(),
            bind = {
                it.bindText(1, WORKSPACE_ID)
                it.bindLong(2, 0L)
                it.bindText(3, "resp")
                it.bindText(4, "resp")
                it.bindText(5, "resp")
                it.bindText(6, "resp")
            }
        ) { it.getText(3) }

        assertTrue(
            "Catalogue must constrain the scan to the active workspace: $details",
            details.any { it.contains("SEARCH p USING INDEX index_products_workspaceId_isArchived_name") }
        )
        assertTrue(
            "Barcode matching must use the workspace/product lookup index: $details",
            details.any { it.contains("SEARCH pc USING INDEX index_product_codes_workspaceId_productId") }
        )
        assertTrue(
            "Audit should explicitly detect the NOCASE sort requiring a temporary B-tree: $details",
            details.any { it.contains("USE TEMP B-TREE") }
        )
    }

    private suspend fun loadFirstPage(workspaceId: String, query: String, includeArchived: Boolean): List<ProductEntity> {
        val source = database.productDao().pagingCatalogue(workspaceId, query, includeArchived)
        val result = source.load(
            PagingSource.LoadParams.Refresh<Int>(key = null, loadSize = 20, placeholdersEnabled = false)
        )
        assertTrue("Expected a page, got $result", result is PagingSource.LoadResult.Page)
        return (result as PagingSource.LoadResult.Page).data
    }

    private suspend fun seedWorkspace(id: String) {
        database.workspaceDao().insert(
            WorkspaceEntity(
                id = id,
                name = "Workspace $id",
                iconKey = "wallet",
                colorKey = "green",
                currencyCode = "DZD",
                createdAt = FIXED_TIME,
                updatedAt = FIXED_TIME
            )
        )
    }

    private fun product(
        id: String,
        workspaceId: String,
        name: String,
        archived: Boolean = false,
        createdAt: Long = FIXED_TIME
    ) = ProductEntity(
        id = id,
        workspaceId = workspaceId,
        name = name,
        internalCode = null,
        unit = "unit",
        latestPurchasePriceMinor = null,
        latestPurchaseAt = null,
        createdAt = createdAt,
        updatedAt = createdAt,
        isArchived = archived
    )

    private companion object {
        const val WORKSPACE_ID = "paging-workspace"
        const val OTHER_WORKSPACE_ID = "other-paging-workspace"
        const val PRODUCT_COUNT = 257
        const val PAGE_SIZE = 50
        const val FIXED_TIME = 1_800_000_000_000L
    }
}
