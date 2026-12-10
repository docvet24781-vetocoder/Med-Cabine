package com.medcabine.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        WorkspaceEntity::class,
        ProductEntity::class,
        ProductCodeEntity::class,
        PriceHistoryEntity::class,
        OperationEntity::class,
        PaymentAllocationEntity::class,
        PurchaseLineEntity::class,
        TransferEntity::class
    ],
    version = 7,
    exportSchema = true
)
abstract class MedCabineDatabase : RoomDatabase() {
    abstract fun workspaceDao(): WorkspaceDao
    abstract fun productDao(): ProductDao
    abstract fun productCodeDao(): ProductCodeDao
    abstract fun operationDao(): OperationDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS products (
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
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_products_workspaceId_isArchived_name ON products(workspaceId, isArchived, name)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_products_workspaceId_internalCode ON products(workspaceId, internalCode)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS price_history (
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
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_price_history_workspaceId_productId_purchaseAt ON price_history(workspaceId, productId, purchaseAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_price_history_productId ON price_history(productId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_price_history_purchaseOperationId_productId ON price_history(purchaseOperationId, productId)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS operations (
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
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_operations_workspaceId_occurredAt ON operations(workspaceId, occurredAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_operations_workspaceId_operationType_occurredAt ON operations(workspaceId, operationType, occurredAt)")

                db.execSQL("""
                    INSERT INTO operations (id, workspaceId, operationType, amountMinor, occurredAt, createdAt, note, isVoided)
                    SELECT purchaseOperationId, workspaceId, 'PURCHASE', 0, MIN(purchaseAt), MIN(recordedAt),
                           'Migrated price history; original purchase total unavailable', 0
                    FROM price_history
                    GROUP BY purchaseOperationId, workspaceId
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS payment_allocations (
                        id TEXT NOT NULL PRIMARY KEY,
                        paymentOperationId TEXT NOT NULL,
                        purchaseOperationId TEXT NOT NULL,
                        amountMinor INTEGER NOT NULL,
                        FOREIGN KEY(paymentOperationId) REFERENCES operations(id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(purchaseOperationId) REFERENCES operations(id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_payment_allocations_paymentOperationId ON payment_allocations(paymentOperationId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_payment_allocations_purchaseOperationId ON payment_allocations(purchaseOperationId)")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS purchase_lines (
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
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchase_lines_operationId ON purchase_lines(operationId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchase_lines_productId ON purchase_lines(productId)")

                db.execSQL("""
                    CREATE TABLE price_history_new (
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
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO price_history_new
                    SELECT id, workspaceId, productId, purchaseOperationId, priceMinor, purchaseAt, recordedAt
                    FROM price_history
                """.trimIndent())
                db.execSQL("DROP TABLE price_history")
                db.execSQL("ALTER TABLE price_history_new RENAME TO price_history")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_price_history_workspaceId_productId_purchaseAt ON price_history(workspaceId, productId, purchaseAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_price_history_productId ON price_history(productId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_price_history_purchaseOperationId_productId ON price_history(purchaseOperationId, productId)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS product_codes (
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
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_product_codes_workspaceId_value ON product_codes(workspaceId, value)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_product_codes_productId ON product_codes(productId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_product_codes_workspaceId_productId ON product_codes(workspaceId, productId)")
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_products_workspaceId_id ON products(workspaceId, id)")
                db.execSQL("""
                    CREATE TABLE product_codes_new (
                        id TEXT NOT NULL PRIMARY KEY,
                        workspaceId TEXT NOT NULL,
                        productId TEXT NOT NULL,
                        value TEXT NOT NULL,
                        format TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        FOREIGN KEY(workspaceId, productId) REFERENCES products(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO product_codes_new (id, workspaceId, productId, value, format, createdAt)
                    SELECT id, workspaceId, productId, value, format, createdAt FROM product_codes
                """.trimIndent())
                db.execSQL("DROP TABLE product_codes")
                db.execSQL("ALTER TABLE product_codes_new RENAME TO product_codes")
                db.execSQL("CREATE UNIQUE INDEX index_product_codes_workspaceId_value ON product_codes(workspaceId, value)")
                db.execSQL("CREATE INDEX index_product_codes_productId ON product_codes(productId)")
                db.execSQL("CREATE INDEX index_product_codes_workspaceId_productId ON product_codes(workspaceId, productId)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE operations ADD COLUMN supplierName TEXT") }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS workspace_transfers (
                        id TEXT NOT NULL PRIMARY KEY, sourceWorkspaceId TEXT NOT NULL, destinationWorkspaceId TEXT NOT NULL,
                        sourceOperationId TEXT NOT NULL, destinationOperationId TEXT NOT NULL, amountMinor INTEGER NOT NULL,
                        occurredAt INTEGER NOT NULL, createdAt INTEGER NOT NULL, note TEXT,
                        FOREIGN KEY(sourceWorkspaceId) REFERENCES workspaces(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(destinationWorkspaceId) REFERENCES workspaces(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(sourceOperationId) REFERENCES operations(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(destinationOperationId) REFERENCES operations(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_workspace_transfers_sourceOperationId ON workspace_transfers(sourceOperationId)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_workspace_transfers_destinationOperationId ON workspace_transfers(destinationOperationId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_transfers_sourceWorkspaceId_occurredAt ON workspace_transfers(sourceWorkspaceId, occurredAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_workspace_transfers_destinationWorkspaceId_occurredAt ON workspace_transfers(destinationWorkspaceId, occurredAt)")
            }
        }

    }
}
