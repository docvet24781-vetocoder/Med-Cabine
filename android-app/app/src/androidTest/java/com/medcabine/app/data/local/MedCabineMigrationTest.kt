package com.medcabine.app.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.medcabine.app.data.assertIndexExists
import com.medcabine.app.data.assertNoForeignKeyViolations
import com.medcabine.app.data.hasRow
import com.medcabine.app.data.readInt
import com.medcabine.app.data.readRows
import com.medcabine.app.data.readString
import kotlinx.coroutines.runBlocking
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
    fun migratesVersion1ThroughVersion9AndPreservesWorkspace() = runBlocking {
        val name = newDatabaseName()
        createVersion1Database(name)

        val database = openCurrentDatabase(name)
        try {
            assertEquals(1, database.readInt("SELECT COUNT(*) FROM workspaces"))
            assertEquals("workspace-1", database.readString("SELECT id FROM workspaces"))
            assertEquals(0, database.readInt("SELECT COUNT(*) FROM products"))
            assertEquals(0, database.readInt("SELECT COUNT(*) FROM product_codes"))
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, database.readInt("PRAGMA user_version"))
            database.assertIndexExists("index_stock_movements_workspaceId_idempotencyKey")
            assertTrue(database.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'purchase_requests'"))
            database.assertIndexExists("index_purchase_requests_workspaceId_operationId")
            database.assertIndexExists("index_stock_movements_workspaceId_productId_occurredAt_createdAt")
            assertTrue(database.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'stock_movements'"))
            database.assertIndexExists("index_operations_workspaceId_id")
            database.assertIndexExists("index_purchase_lines_workspaceId_operationId")
            database.assertIndexExists("index_purchase_lines_workspaceId_productId")
            database.assertIndexExists("index_price_history_workspaceId_purchaseOperationId")
            database.assertIndexExists("index_payment_allocations_workspaceId_paymentOperationId")
            database.assertIndexExists("index_payment_allocations_workspaceId_purchaseOperationId")
            database.assertNoForeignKeyViolations("Foreign-key violations after v1→v9 migration")
            database.assertIndexExists("index_product_codes_workspaceId_value")
            database.assertIndexExists("index_product_codes_workspaceId_productId")
            database.assertIndexExists("index_products_workspaceId_id")
            database.assertIndexExists("index_workspace_transfers_sourceOperationId")
            database.assertIndexExists("index_workspace_transfers_destinationOperationId")
            database.assertIndexExists("index_workspace_transfers_sourceWorkspaceId_sourceOperationId")
            database.assertIndexExists("index_workspace_transfers_destinationWorkspaceId_destinationOperationId")
            assertTrue(database.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'workspace_transfers'"))
            assertTrue(database.readRows("PRAGMA table_info(operations)") { it.getText(1) }.contains("supplierName"))
        } finally {
            database.close()
        }
    }


    @Test
    fun migratesVersion9Through12AndCreatesPurchaseAndSaleRequestRegistries() = runBlocking {
        val name = newDatabaseName()
        val current = openCurrentDatabase(name)
        try {
            // Force the bundled SQLite driver to create and open the on-disk database
            // before the test reopens it through Android's platform SQLite API.
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, current.readInt("PRAGMA user_version"))
        } finally {
            current.close()
        }
        val databaseFile = context.getDatabasePath(name)
        check(databaseFile.exists()) { "Room did not create the migration test database file." }
        val legacy = SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            legacy.execSQL("DROP TABLE IF EXISTS sale_requests")
            legacy.execSQL("DROP TABLE IF EXISTS sale_lines")
            legacy.execSQL("DROP TABLE IF EXISTS purchase_requests")
            legacy.version = 9
        } finally {
            legacy.close()
        }
        val migrated = openCurrentDatabase(name)
        try {
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, migrated.readInt("PRAGMA user_version"))
            assertTrue(migrated.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'purchase_requests'"))
            migrated.assertIndexExists("index_purchase_requests_workspaceId_operationId")
            assertEquals(
                listOf("workspaceId", "requestId", "operationId", "payloadFingerprint"),
                migrated.readRows("PRAGMA table_info(purchase_requests)") { it.getText(1) }
            )
            assertTrue(migrated.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sale_lines'"))
            assertTrue(migrated.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sale_requests'"))
            migrated.assertIndexExists("index_sale_lines_workspaceId_operationId")
            migrated.assertIndexExists("index_sale_lines_workspaceId_productId")
            migrated.assertIndexExists("index_sale_requests_workspaceId_operationId")
            migrated.assertNoForeignKeyViolations("Foreign-key violations after v9→v12 purchase, sale and draft migrations")
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migratesVersion10Through12CreatesSaleTablesAndPreservesPurchaseRegistry() = runBlocking {
        val name = newDatabaseName()
        val current = openCurrentDatabase(name)
        try {
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, current.readInt("PRAGMA user_version"))
        } finally {
            current.close()
        }

        val legacy = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            // Simulate a genuine v10 installation: purchase idempotency exists,
            // while the two v11 sale tables and their indexes do not.
            legacy.execSQL("DROP TABLE IF EXISTS sale_requests")
            legacy.execSQL("DROP TABLE IF EXISTS sale_lines")
            legacy.version = 10
        } finally {
            legacy.close()
        }

        val migrated = openCurrentDatabase(name)
        try {
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, migrated.readInt("PRAGMA user_version"))
            assertTrue(migrated.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'purchase_requests'"))
            assertTrue(migrated.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sale_lines'"))
            assertTrue(migrated.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sale_requests'"))
            assertEquals(
                listOf("workspaceId", "requestId", "operationId", "payloadFingerprint", "customerName"),
                migrated.readRows("PRAGMA table_info(sale_requests)") { it.getText(1) }
            )
            migrated.assertIndexExists("index_sale_lines_workspaceId_operationId")
            migrated.assertIndexExists("index_sale_lines_workspaceId_productId")
            migrated.assertIndexExists("index_sale_requests_workspaceId_operationId")
            migrated.assertIndexExists("index_purchase_requests_workspaceId_operationId")
            migrated.assertNoForeignKeyViolations("Foreign-key violations after v10→v12 sale and draft migrations")
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migratesVersion11To12AndCreatesWorkspaceScopedSaleDraftTable() = runBlocking {
        val name = newDatabaseName()
        val current = openCurrentDatabase(name)
        try {
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, current.readInt("PRAGMA user_version"))
        } finally {
            current.close()
        }

        val legacy = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            legacy.execSQL("DROP TABLE IF EXISTS sale_drafts")
            legacy.version = 11
        } finally {
            legacy.close()
        }

        val migrated = openCurrentDatabase(name)
        try {
            assertEquals(12, migrated.readInt("PRAGMA user_version"))
            assertTrue(migrated.hasRow("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sale_drafts'"))
            assertEquals(
                listOf("workspaceId", "requestId", "customerName", "note", "linesPayload", "updatedAt"),
                migrated.readRows("PRAGMA table_info(sale_drafts)") { it.getText(1) }
            )
            migrated.assertNoForeignKeyViolations("Foreign-key violations after v11→v12 sale draft migration")
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migratesVersion2PriceHistoryAndCreatesExplicitLegacyPurchase() = runBlocking {
        val name = newDatabaseName()
        createVersion2DatabaseWithLegacyPrice(name)

        val database = openCurrentDatabase(name)
        try {
            assertEquals(1, database.readInt("SELECT COUNT(*) FROM products WHERE id = 'product-1'"))
            assertEquals(1, database.readInt("SELECT COUNT(*) FROM price_history WHERE id = 'price-1' AND priceMinor = 1250"))

            data class LegacyPurchase(val type: String, val amount: Long, val note: String, val supplierIsNull: Boolean)
            val legacyPurchase = database.readRows(
                "SELECT operationType, amountMinor, note, supplierName FROM operations WHERE id = 'legacy-purchase-1'"
            ) { LegacyPurchase(it.getText(0), it.getLong(1), it.getText(2), it.isNull(3)) }.single()
            assertEquals("PURCHASE", legacyPurchase.type)
            assertEquals(0L, legacyPurchase.amount)
            assertTrue(legacyPurchase.note.contains("original purchase total unavailable"))
            assertTrue(legacyPurchase.supplierIsNull)

            assertEquals(0, database.readInt("SELECT COUNT(*) FROM purchase_lines"))
            assertEquals(0, database.readInt("SELECT COUNT(*) FROM product_codes"))
            database.assertNoForeignKeyViolations("Foreign-key violations after v2→v8 migration")
            database.assertIndexExists("index_price_history_purchaseOperationId_productId")
            database.assertIndexExists("index_product_codes_workspaceId_value")
            database.assertIndexExists("index_products_workspaceId_id")
        } finally {
            database.close()
        }
    }

    @Test
    fun migratesVersion7WorkspaceTransfersAndPreservesBothOperationLinks() = runBlocking {
        val name = newDatabaseName()
        val database = openCurrentDatabase(name)
        try {
            database.workspaceDao().insert(
                WorkspaceEntity("source-workspace", "Source", "wallet", "green", "DZD", 1L, 1L)
            )
            database.workspaceDao().insert(
                WorkspaceEntity("destination-workspace", "Destination", "wallet", "green", "DZD", 1L, 1L)
            )
            database.operationDao().insert(
                OperationEntity("source-operation", "source-workspace", "TRANSFER_OUT", 500L, 2L, 2L, null)
            )
            database.operationDao().insert(
                OperationEntity("destination-operation", "destination-workspace", "TRANSFER_IN", 500L, 2L, 2L, null)
            )
            database.operationDao().insertTransfer(
                TransferEntity(
                    "transfer-legacy",
                    "source-workspace",
                    "destination-workspace",
                    "source-operation",
                    "destination-operation",
                    500L,
                    2L,
                    2L,
                    "legacy transfer"
                )
            )
        } finally {
            database.close()
        }

        // Recreate the v7 transfer table shape (single-column operation FKs) while
        // preserving a real transfer row, then let the production 7→8→9 migration chain run.
        val legacy = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            legacy.execSQL("DROP TABLE IF EXISTS sale_requests")
            legacy.execSQL("DROP TABLE IF EXISTS sale_lines")
            legacy.execSQL("DROP TABLE workspace_transfers")
            legacy.execSQL(
                """
                CREATE TABLE workspace_transfers (
                    id TEXT NOT NULL PRIMARY KEY,
                    sourceWorkspaceId TEXT NOT NULL,
                    destinationWorkspaceId TEXT NOT NULL,
                    sourceOperationId TEXT NOT NULL,
                    destinationOperationId TEXT NOT NULL,
                    amountMinor INTEGER NOT NULL,
                    occurredAt INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL,
                    note TEXT,
                    FOREIGN KEY(sourceWorkspaceId) REFERENCES workspaces(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(destinationWorkspaceId) REFERENCES workspaces(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(sourceOperationId) REFERENCES operations(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(destinationOperationId) REFERENCES operations(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            legacy.execSQL("CREATE UNIQUE INDEX index_workspace_transfers_sourceOperationId ON workspace_transfers(sourceOperationId)")
            legacy.execSQL("CREATE UNIQUE INDEX index_workspace_transfers_destinationOperationId ON workspace_transfers(destinationOperationId)")
            legacy.execSQL("CREATE INDEX index_workspace_transfers_sourceWorkspaceId_occurredAt ON workspace_transfers(sourceWorkspaceId, occurredAt)")
            legacy.execSQL("CREATE INDEX index_workspace_transfers_destinationWorkspaceId_occurredAt ON workspace_transfers(destinationWorkspaceId, occurredAt)")
            val transfer = ContentValues().apply {
                put("id", "transfer-legacy")
                put("sourceWorkspaceId", "source-workspace")
                put("destinationWorkspaceId", "destination-workspace")
                put("sourceOperationId", "source-operation")
                put("destinationOperationId", "destination-operation")
                put("amountMinor", 500L)
                put("occurredAt", 2L)
                put("createdAt", 2L)
                put("note", "legacy transfer")
            }
            assertEquals(1L, legacy.insertOrThrow("workspace_transfers", null, transfer))
            // The fixture was created from the current schema (v9); remove v8→v9
            // objects before marking it as v7 so the production migration chain sees
            // the same schema shape as a real v7 installation.
            legacy.execSQL("DROP TABLE IF EXISTS stock_movements")
            legacy.execSQL("DROP TABLE IF EXISTS sale_requests")
            legacy.execSQL("DROP TABLE IF EXISTS sale_lines")
            legacy.execSQL("DROP TABLE IF EXISTS purchase_requests")
            legacy.version = 7
        } finally {
            legacy.close()
        }

        val migrated = openCurrentDatabase(name)
        try {
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, migrated.readInt("PRAGMA user_version"))
            assertEquals(
                1,
                migrated.readInt("SELECT COUNT(*) FROM workspace_transfers WHERE id = 'transfer-legacy'")
            )
            assertEquals(
                "source-operation",
                migrated.readString(
                    "SELECT sourceOperationId FROM workspace_transfers WHERE id = 'transfer-legacy'"
                )
            )
            assertEquals(
                "destination-operation",
                migrated.readString(
                    "SELECT destinationOperationId FROM workspace_transfers WHERE id = 'transfer-legacy'"
                )
            )
            migrated.assertNoForeignKeyViolations(
                "Foreign-key violations after v7→v9 transfer migration"
            )
            data class ForeignKeyColumn(
                val id: Int,
                val sequence: Int,
                val table: String,
                val from: String,
                val to: String
            )
            val foreignKeys = migrated.readRows(
                "PRAGMA foreign_key_list(workspace_transfers)"
            ) {
                ForeignKeyColumn(
                    id = it.getInt(0),
                    sequence = it.getInt(1),
                    table = it.getText(2),
                    from = it.getText(3),
                    to = it.getText(4)
                )
            }
            val operationForeignKeyGroups = foreignKeys
                .filter { it.table == "operations" }
                .groupBy { it.id }
                .values
                .map { group -> group.sortedBy { it.sequence } }
                .map { group -> group.map { it.from to it.to } }

            assertEquals(2, operationForeignKeyGroups.size)
            assertTrue(
                operationForeignKeyGroups.contains(
                    listOf("sourceWorkspaceId" to "workspaceId", "sourceOperationId" to "id")
                )
            )
            assertTrue(
                operationForeignKeyGroups.contains(
                    listOf("destinationWorkspaceId" to "workspaceId", "destinationOperationId" to "id")
                )
            )
        } finally {
            migrated.close()
        }
    }


    @Test
    fun migratesVersion8PurchaseLinesIntoStockLedger() = runBlocking {
        val name = newDatabaseName()
        val database = openCurrentDatabase(name)
        try {
            database.workspaceDao().insert(WorkspaceEntity("stock-workspace", "Stock", "wallet", "green", "DZD", 1L, 1L))
            database.productDao().insertProduct(
                ProductEntity("stock-product", "stock-workspace", "Legacy product", null, "piece", null, null, 1L, 1L)
            )
            database.operationDao().insert(
                OperationEntity("legacy-stock-purchase", "stock-workspace", "PURCHASE", 3_000L, 10L, 11L, null)
            )
            database.operationDao().insertPurchaseLines(
                listOf(PurchaseLineEntity("legacy-stock-line", "stock-workspace", "legacy-stock-purchase", "stock-product", 2_500L, 1_200L, 3_000L))
            )
        } finally {
            database.close()
        }

        val legacy = SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            legacy.execSQL("DROP TABLE IF EXISTS stock_movements")
            legacy.execSQL("DROP TABLE IF EXISTS purchase_requests")
            legacy.version = 8
        } finally {
            legacy.close()
        }

        val migrated = openCurrentDatabase(name)
        try {
            assertEquals(MedCabineDatabase.SCHEMA_VERSION, migrated.readInt("PRAGMA user_version"))
            assertEquals(2_500L, migrated.stockMovementDao().getBalance("stock-workspace", "stock-product"))
            assertEquals(1, migrated.readInt("SELECT COUNT(*) FROM stock_movements WHERE sourceLineId = 'legacy-stock-line' AND idempotencyKey = 'purchase:legacy-stock-line'"))
            val values = migrated.readRows(
                "SELECT quantityDeltaMilli, quantityBeforeMilli, quantityAfterMilli, movementType FROM stock_movements WHERE sourceLineId = 'legacy-stock-line'"
            ) { listOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getText(3)) }.single()
            assertEquals(listOf(2_500L, 0L, 2_500L, "PURCHASE"), values)
            migrated.assertNoForeignKeyViolations("Foreign-key violations after v8→v9 stock backfill")
        } finally {
            migrated.close()
        }
    }

    private fun newDatabaseName(): String =
        "migration-${UUID.randomUUID()}.db".also(databaseNames::add)

    private fun openCurrentDatabase(name: String): MedCabineDatabase =
        MedCabineDatabaseFactory.create(context, name)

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

}