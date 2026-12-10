package com.medcabine.app.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MedCabineMigrationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun migratesVersion1ThroughVersion7AndPreservesWorkspace() {
        val name = newDatabaseName()
        createVersion1Database(name)

        val database = openCurrentDatabase(name)
        try {
            val sql = database.openHelper.readableDatabase
            assertEquals(1, sql.query("SELECT COUNT(*) FROM workspaces").use { it.moveToFirst(); it.getInt(0) })
            assertEquals("workspace-1", sql.query("SELECT id FROM workspaces").use { it.moveToFirst(); it.getString(0) })
            assertEquals(0, sql.query("SELECT COUNT(*) FROM products").use { it.moveToFirst(); it.getInt(0) })
            assertEquals(0, sql.query("SELECT COUNT(*) FROM product_codes").use { it.moveToFirst(); it.getInt(0) })
            assertForeignKeysAreValid(sql)
            assertIndexExists(sql, "index_product_codes_workspaceId_value")
            assertIndexExists(sql, "index_product_codes_workspaceId_productId")
            assertIndexExists(sql, "index_products_workspaceId_id")
            assertIndexExists(sql, "index_workspace_transfers_sourceOperationId")
            assertIndexExists(sql, "index_workspace_transfers_destinationOperationId")
            assertTrue(sql.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'workspace_transfers'").use { it.moveToFirst() })
            assertTrue(sql.query("PRAGMA table_info(operations)").use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == "supplierName") found = true
                found
            })
        } finally {
            database.close()
        }
    }

    @Test
    fun migratesVersion2PriceHistoryAndCreatesExplicitLegacyPurchase() {
        val name = newDatabaseName()
        createVersion2DatabaseWithLegacyPrice(name)

        val database = openCurrentDatabase(name)
        try {
            val sql = database.openHelper.readableDatabase
            assertEquals(1, sql.query("SELECT COUNT(*) FROM products WHERE id = 'product-1'").use { it.moveToFirst(); it.getInt(0) })
            assertEquals(1, sql.query("SELECT COUNT(*) FROM price_history WHERE id = 'price-1' AND priceMinor = 1250").use { it.moveToFirst(); it.getInt(0) })

            sql.query(
                "SELECT operationType, amountMinor, note, supplierName FROM operations WHERE id = 'legacy-purchase-1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("PURCHASE", cursor.getString(0))
                assertEquals(0L, cursor.getLong(1))
                assertTrue(cursor.getString(2).contains("original purchase total unavailable"))
                assertTrue(cursor.isNull(3))
            }

            assertEquals(0, sql.query("SELECT COUNT(*) FROM purchase_lines").use { it.moveToFirst(); it.getInt(0) })
            assertEquals(0, sql.query("SELECT COUNT(*) FROM product_codes").use { it.moveToFirst(); it.getInt(0) })
            assertForeignKeysAreValid(sql)
            assertIndexExists(sql, "index_price_history_purchaseOperationId_productId")
            assertIndexExists(sql, "index_product_codes_workspaceId_value")
            assertIndexExists(sql, "index_products_workspaceId_id")
        } finally {
            database.close()
        }
    }

    private fun newDatabaseName(): String =
        "migration-${UUID.randomUUID()}.db".also(databaseNames::add)

    private fun openCurrentDatabase(name: String): MedCabineDatabase =
        Room.databaseBuilder(context, MedCabineDatabase::class.java, name)
            .addMigrations(
                MedCabineDatabase.MIGRATION_1_2,
                MedCabineDatabase.MIGRATION_2_3,
                MedCabineDatabase.MIGRATION_3_4,
                MedCabineDatabase.MIGRATION_4_5,
                MedCabineDatabase.MIGRATION_5_6,
                MedCabineDatabase.MIGRATION_6_7
            )
            .build()

    private fun createVersion1Database(name: String) {
        val db = createRawDatabase(name)
        try {
            createWorkspaceTable(db)
            insertWorkspace(db)
            db.version = 1
        } finally {
            db.close()
        }
    }

    private fun createVersion2DatabaseWithLegacyPrice(name: String) {
        val db = createRawDatabase(name)
        try {
            createWorkspaceTable(db)
            insertWorkspace(db)
            db.execSQL(
                """
                CREATE TABLE products (
                    id TEXT NOT NULL PRIMARY KEY,
                    workspaceId TEXT NOT NULL,
                    name TEXT NOT NULL,
                    internalCode TEXT,
                    unit TEXT NOT NULL,
                    latestPurchasePriceMinor INTEGER,
                    latestPurchaseAt INTEGER,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    isArchived INTEGER NOT NULL,
                    FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_products_workspaceId_isArchived_name ON products(workspaceId, isArchived, name)")
            db.execSQL("CREATE UNIQUE INDEX index_products_workspaceId_internalCode ON products(workspaceId, internalCode)")
            db.execSQL(
                """
                CREATE TABLE price_history (
                    id TEXT NOT NULL PRIMARY KEY,
                    workspaceId TEXT NOT NULL,
                    productId TEXT NOT NULL,
                    purchaseOperationId TEXT NOT NULL,
                    priceMinor INTEGER NOT NULL,
                    purchaseAt INTEGER NOT NULL,
                    recordedAt INTEGER NOT NULL,
                    FOREIGN KEY(productId) REFERENCES products(id)
                        ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_price_history_workspaceId_productId_purchaseAt ON price_history(workspaceId, productId, purchaseAt)")
            db.execSQL("CREATE INDEX index_price_history_productId ON price_history(productId)")
            db.execSQL("CREATE UNIQUE INDEX index_price_history_purchaseOperationId_productId ON price_history(purchaseOperationId, productId)")

            val product = ContentValues().apply {
                put("id", "product-1")
                put("workspaceId", "workspace-1")
                put("name", "Legacy product")
                putNull("internalCode")
                put("unit", "piece")
                put("latestPurchasePriceMinor", 1250L)
                put("latestPurchaseAt", 1_700_000_000_000L)
                put("createdAt", 1_699_000_000_000L)
                put("updatedAt", 1_699_000_000_000L)
                put("isArchived", 0)
            }
            assertEquals(1L, db.insertOrThrow("products", null, product))

            val price = ContentValues().apply {
                put("id", "price-1")
                put("workspaceId", "workspace-1")
                put("productId", "product-1")
                put("purchaseOperationId", "legacy-purchase-1")
                put("priceMinor", 1250L)
                put("purchaseAt", 1_700_000_000_000L)
                put("recordedAt", 1_700_000_000_100L)
            }
            assertEquals(1L, db.insertOrThrow("price_history", null, price))
            db.version = 2
        } finally {
            db.close()
        }
    }

    private fun createRawDatabase(name: String): SQLiteDatabase {
        val file: File = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        context.deleteDatabase(name)
        return SQLiteDatabase.openOrCreateDatabase(file, null)
    }

    private fun createWorkspaceTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE workspaces (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                iconKey TEXT NOT NULL,
                colorKey TEXT NOT NULL,
                currencyCode TEXT NOT NULL,
                createdAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL,
                isArchived INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX index_workspaces_isArchived_updatedAt ON workspaces(isArchived, updatedAt)")
    }

    private fun insertWorkspace(db: SQLiteDatabase) {
        val workspace = ContentValues().apply {
            put("id", "workspace-1")
            put("name", "Legacy workspace")
            put("iconKey", "wallet")
            put("colorKey", "green")
            put("currencyCode", "DZD")
            put("createdAt", 1_699_000_000_000L)
            put("updatedAt", 1_700_000_000_000L)
            put("isArchived", 0)
        }
        assertEquals(1L, db.insertOrThrow("workspaces", null, workspace))
    }

    private fun assertForeignKeysAreValid(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.query("PRAGMA foreign_key_check").use { assertFalse("Foreign-key violations found", it.moveToFirst()) }
    }

    private fun assertIndexExists(db: androidx.sqlite.db.SupportSQLiteDatabase, name: String) {
        db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = ?", arrayOf(name)).use {
            assertTrue("Expected index $name", it.moveToFirst())
        }
    }
}
