package com.medcabine.app.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.database.sqlite.SQLiteConstraintException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class ProductCodeMigrationTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val databaseNames = mutableListOf<String>()

    @After
    fun cleanUp() {
        databaseNames.forEach(context::deleteDatabase)
    }

    @Test
    fun version4To7PreservesExistingCodesAndEnforcesCompositeWorkspaceForeignKey() {
        val name = newDatabaseName()
        createVersion4DatabaseWithProductCode(name)

        val database = Room.databaseBuilder(context, MedCabineDatabase::class.java, name)
            .addMigrations(
                MedCabineDatabase.MIGRATION_4_5,
                MedCabineDatabase.MIGRATION_5_6,
                MedCabineDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()

        try {
            val sql = database.openHelper.writableDatabase

            sql.query(
                "SELECT workspaceId, productId, value, format, createdAt FROM product_codes WHERE id = 'code-1'"
            ).use { cursor ->
                assertTrue("The existing v4 product code must survive migration", cursor.moveToFirst())
                assertEquals("workspace-1", cursor.getString(0))
                assertEquals("product-1", cursor.getString(1))
                assertEquals("0001234567890", cursor.getString(2))
                assertEquals("EAN_13", cursor.getString(3))
                assertEquals(1_700_000_000_000L, cursor.getLong(4))
            }

            assertEquals(
                1,
                sql.query("SELECT COUNT(*) FROM price_history WHERE id = 'price-1' AND priceMinor = 1250")
                    .use { it.moveToFirst(); it.getInt(0) }
            )
            assertForeignKeysAreValid(sql)

            runBlocking { database.workspaceDao().insert(
                WorkspaceEntity(
                    id = "workspace-2",
                    name = "Second workspace",
                    iconKey = "wallet",
                    colorKey = "green",
                    currencyCode = "DZD",
                    createdAt = 1_700_000_000_000L,
                    updatedAt = 1_700_000_000_000L
                )
            ) }
            runBlocking { database.productDao().insertProduct(
                ProductEntity(
                    id = "product-2",
                    workspaceId = "workspace-2",
                    name = "Second product",
                    internalCode = null,
                    unit = "piece",
                    latestPurchasePriceMinor = null,
                    latestPurchaseAt = null,
                    createdAt = 1_700_000_000_000L,
                    updatedAt = 1_700_000_000_000L
                )
            ) }

            val error = runCatching {
                runBlocking { database.productCodeDao().insert(
                    ProductCodeEntity(
                        id = "invalid-cross-workspace",
                        workspaceId = "workspace-1",
                        productId = "product-2",
                        value = "must-not-cross",
                        format = "QR_CODE",
                        createdAt = 1_700_000_000_000L
                    )
                ) }
            }.exceptionOrNull()

            assertTrue(
                "Expected composite foreign-key rejection, got $error",
                error is SQLiteConstraintException
            )
            assertEquals(
                0,
                sql.query("SELECT COUNT(*) FROM product_codes WHERE id = 'invalid-cross-workspace'")
                    .use { it.moveToFirst(); it.getInt(0) }
            )
        } finally {
            database.close()
        }
    }

    private fun newDatabaseName(): String =
        "product-code-migration-${UUID.randomUUID()}.db".also(databaseNames::add)

    private fun createVersion4DatabaseWithProductCode(name: String) {
        val file: File = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        context.deleteDatabase(name)
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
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
                CREATE TABLE operations (
                    id TEXT NOT NULL PRIMARY KEY,
                    workspaceId TEXT NOT NULL,
                    operationType TEXT NOT NULL,
                    amountMinor INTEGER NOT NULL,
                    occurredAt INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL,
                    note TEXT,
                    isVoided INTEGER NOT NULL,
                    FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_operations_workspaceId_occurredAt ON operations(workspaceId, occurredAt)")
            db.execSQL("CREATE INDEX index_operations_workspaceId_operationType_occurredAt ON operations(workspaceId, operationType, occurredAt)")
            db.execSQL(
                """
                CREATE TABLE payment_allocations (
                    id TEXT NOT NULL PRIMARY KEY,
                    paymentOperationId TEXT NOT NULL,
                    purchaseOperationId TEXT NOT NULL,
                    amountMinor INTEGER NOT NULL,
                    FOREIGN KEY(paymentOperationId) REFERENCES operations(id)
                        ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(purchaseOperationId) REFERENCES operations(id)
                        ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_payment_allocations_paymentOperationId ON payment_allocations(paymentOperationId)")
            db.execSQL("CREATE INDEX index_payment_allocations_purchaseOperationId ON payment_allocations(purchaseOperationId)")
            db.execSQL(
                """
                CREATE TABLE purchase_lines (
                    id TEXT NOT NULL PRIMARY KEY,
                    operationId TEXT NOT NULL,
                    productId TEXT NOT NULL,
                    quantityMilli INTEGER NOT NULL,
                    unitPriceMinor INTEGER NOT NULL,
                    lineTotalMinor INTEGER NOT NULL,
                    FOREIGN KEY(operationId) REFERENCES operations(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(productId) REFERENCES products(id)
                        ON UPDATE NO ACTION ON DELETE RESTRICT
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_purchase_lines_operationId ON purchase_lines(operationId)")
            db.execSQL("CREATE INDEX index_purchase_lines_productId ON purchase_lines(productId)")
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
                    FOREIGN KEY(purchaseOperationId) REFERENCES operations(id)
                        ON UPDATE NO ACTION ON DELETE RESTRICT,
                    FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX index_price_history_workspaceId_productId_purchaseAt ON price_history(workspaceId, productId, purchaseAt)")
            db.execSQL("CREATE INDEX index_price_history_productId ON price_history(productId)")
            db.execSQL("CREATE UNIQUE INDEX index_price_history_purchaseOperationId_productId ON price_history(purchaseOperationId, productId)")
            db.execSQL(
                """
                CREATE TABLE product_codes (
                    id TEXT NOT NULL PRIMARY KEY,
                    workspaceId TEXT NOT NULL,
                    productId TEXT NOT NULL,
                    value TEXT NOT NULL,
                    format TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    FOREIGN KEY(productId) REFERENCES products(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX index_product_codes_workspaceId_value ON product_codes(workspaceId, value)")
            db.execSQL("CREATE INDEX index_product_codes_productId ON product_codes(productId)")
            db.execSQL("CREATE INDEX index_product_codes_workspaceId_productId ON product_codes(workspaceId, productId)")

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
            db.insertOrThrow("workspaces", null, workspace)

            val product = ContentValues().apply {
                put("id", "product-1")
                put("workspaceId", "workspace-1")
                put("name", "Legacy product")
                putNull("internalCode")
                put("unit", "piece")
                putNull("latestPurchasePriceMinor")
                putNull("latestPurchaseAt")
                put("createdAt", 1_699_000_000_000L)
                put("updatedAt", 1_700_000_000_000L)
                put("isArchived", 0)
            }
            db.insertOrThrow("products", null, product)

            val operation = ContentValues().apply {
                put("id", "purchase-1")
                put("workspaceId", "workspace-1")
                put("operationType", "PURCHASE")
                put("amountMinor", 1250L)
                put("occurredAt", 1_700_000_000_000L)
                put("createdAt", 1_700_000_000_100L)
                putNull("note")
                put("isVoided", 0)
            }
            db.insertOrThrow("operations", null, operation)

            val priceHistory = ContentValues().apply {
                put("id", "price-1")
                put("workspaceId", "workspace-1")
                put("productId", "product-1")
                put("purchaseOperationId", "purchase-1")
                put("priceMinor", 1250L)
                put("purchaseAt", 1_700_000_000_000L)
                put("recordedAt", 1_700_000_000_100L)
            }
            db.insertOrThrow("price_history", null, priceHistory)

            val code = ContentValues().apply {
                put("id", "code-1")
                put("workspaceId", "workspace-1")
                put("productId", "product-1")
                put("value", "0001234567890")
                put("format", "EAN_13")
                put("createdAt", 1_700_000_000_000L)
            }
            db.insertOrThrow("product_codes", null, code)
            db.version = 4
        } finally {
            db.close()
        }
    }

    private fun assertForeignKeysAreValid(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.query("PRAGMA foreign_key_check").use {
            assertFalse("Foreign-key violations found after v4→v5 migration", it.moveToFirst())
        }
    }
}
