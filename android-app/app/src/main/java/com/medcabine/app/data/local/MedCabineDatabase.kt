package com.medcabine.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.execSQL

@Database(
    entities = [
        WorkspaceEntity::class,
        ProductEntity::class,
        ProductCodeEntity::class,
        PriceHistoryEntity::class,
        OperationEntity::class,
        PaymentAllocationEntity::class,
        PurchaseLineEntity::class,
        TransferEntity::class,
        StockMovementEntity::class,
        PurchaseRequestEntity::class,
        SaleLineEntity::class,
        SaleRequestEntity::class,
        SaleDraftEntity::class
    ],
    // Room KSP must see a literal annotation argument; keep SCHEMA_VERSION synchronized below.
    version = 12,
    exportSchema = true
)
abstract class MedCabineDatabase : RoomDatabase() {
    abstract fun workspaceDao(): WorkspaceDao
    abstract fun productDao(): ProductDao
    abstract fun productCodeDao(): ProductCodeDao
    abstract fun operationDao(): OperationDao
    abstract fun stockMovementDao(): StockMovementDao

    companion object {
        const val SCHEMA_VERSION = 12

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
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
                execSQL("CREATE INDEX IF NOT EXISTS index_products_workspaceId_isArchived_name ON products(workspaceId, isArchived, name)")
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_products_workspaceId_internalCode ON products(workspaceId, internalCode)")
                execSQL("""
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
                execSQL("CREATE INDEX IF NOT EXISTS index_price_history_workspaceId_productId_purchaseAt ON price_history(workspaceId, productId, purchaseAt)")
                execSQL("CREATE INDEX IF NOT EXISTS index_price_history_productId ON price_history(productId)")
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_price_history_purchaseOperationId_productId ON price_history(purchaseOperationId, productId)")
            
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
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
                execSQL("CREATE INDEX IF NOT EXISTS index_operations_workspaceId_occurredAt ON operations(workspaceId, occurredAt)")
                execSQL("CREATE INDEX IF NOT EXISTS index_operations_workspaceId_operationType_occurredAt ON operations(workspaceId, operationType, occurredAt)")

                execSQL("""
                    INSERT INTO operations (id, workspaceId, operationType, amountMinor, occurredAt, createdAt, note, isVoided)
                    SELECT purchaseOperationId, workspaceId, 'PURCHASE', 0, MIN(purchaseAt), MIN(recordedAt),
                           'Migrated price history; original purchase total unavailable', 0
                    FROM price_history
                    GROUP BY purchaseOperationId, workspaceId
                """.trimIndent())

                execSQL("""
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
                execSQL("CREATE INDEX IF NOT EXISTS index_payment_allocations_paymentOperationId ON payment_allocations(paymentOperationId)")
                execSQL("CREATE INDEX IF NOT EXISTS index_payment_allocations_purchaseOperationId ON payment_allocations(purchaseOperationId)")

                execSQL("""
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
                execSQL("CREATE INDEX IF NOT EXISTS index_purchase_lines_operationId ON purchase_lines(operationId)")
                execSQL("CREATE INDEX IF NOT EXISTS index_purchase_lines_productId ON purchase_lines(productId)")

                execSQL("""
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
                execSQL("""
                    INSERT INTO price_history_new
                    SELECT id, workspaceId, productId, purchaseOperationId, priceMinor, purchaseAt, recordedAt
                    FROM price_history
                """.trimIndent())
                execSQL("DROP TABLE price_history")
                execSQL("ALTER TABLE price_history_new RENAME TO price_history")
                execSQL("CREATE INDEX IF NOT EXISTS index_price_history_workspaceId_productId_purchaseAt ON price_history(workspaceId, productId, purchaseAt)")
                execSQL("CREATE INDEX IF NOT EXISTS index_price_history_productId ON price_history(productId)")
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_price_history_purchaseOperationId_productId ON price_history(purchaseOperationId, productId)")
            
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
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
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_product_codes_workspaceId_value ON product_codes(workspaceId, value)")
                execSQL("CREATE INDEX IF NOT EXISTS index_product_codes_productId ON product_codes(productId)")
                execSQL("CREATE INDEX IF NOT EXISTS index_product_codes_workspaceId_productId ON product_codes(workspaceId, productId)")
            
            }
        }
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_products_workspaceId_id ON products(workspaceId, id)")
                execSQL("""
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
                execSQL("""
                    INSERT INTO product_codes_new (id, workspaceId, productId, value, format, createdAt)
                    SELECT id, workspaceId, productId, value, format, createdAt FROM product_codes
                """.trimIndent())
                execSQL("DROP TABLE product_codes")
                execSQL("ALTER TABLE product_codes_new RENAME TO product_codes")
                execSQL("CREATE UNIQUE INDEX index_product_codes_workspaceId_value ON product_codes(workspaceId, value)")
                execSQL("CREATE INDEX index_product_codes_productId ON product_codes(productId)")
                execSQL("CREATE INDEX index_product_codes_workspaceId_productId ON product_codes(workspaceId, productId)")
            
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) { execSQL("ALTER TABLE operations ADD COLUMN supplierName TEXT") 
            }
        }
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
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
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_workspace_transfers_sourceOperationId ON workspace_transfers(sourceOperationId)")
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_workspace_transfers_destinationOperationId ON workspace_transfers(destinationOperationId)")
                execSQL("CREATE INDEX IF NOT EXISTS index_workspace_transfers_sourceWorkspaceId_occurredAt ON workspace_transfers(sourceWorkspaceId, occurredAt)")
                execSQL("CREATE INDEX IF NOT EXISTS index_workspace_transfers_destinationWorkspaceId_occurredAt ON workspace_transfers(destinationWorkspaceId, occurredAt)")
            
            }
        }


        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) {
                // Reject inconsistent legacy rows before rebuilding; never silently reassign ownership.
                execSQL("CREATE TEMP TABLE migration_workspace_guard (valid INTEGER NOT NULL CHECK(valid = 1))")
                execSQL("""
                    INSERT INTO migration_workspace_guard
                    SELECT CASE WHEN EXISTS (
                        SELECT 1
                        FROM purchase_lines line
                        LEFT JOIN operations operation ON operation.id = line.operationId
                        LEFT JOIN products product ON product.id = line.productId
                        WHERE operation.id IS NULL OR product.id IS NULL
                           OR operation.workspaceId != product.workspaceId
                    ) THEN 0 ELSE 1 END
                """.trimIndent())
                execSQL("""
                    INSERT INTO migration_workspace_guard
                    SELECT CASE WHEN EXISTS (
                        SELECT 1
                        FROM price_history history
                        LEFT JOIN products product ON product.id = history.productId
                        LEFT JOIN operations operation ON operation.id = history.purchaseOperationId
                        WHERE product.id IS NULL OR operation.id IS NULL
                           OR history.workspaceId != product.workspaceId
                           OR history.workspaceId != operation.workspaceId
                           OR operation.operationType != 'PURCHASE'
                    ) THEN 0 ELSE 1 END
                """.trimIndent())
                execSQL("""
                    INSERT INTO migration_workspace_guard
                    SELECT CASE WHEN EXISTS (
                        SELECT 1
                        FROM workspace_transfers transfer
                        LEFT JOIN operations sourceOperation
                            ON sourceOperation.id = transfer.sourceOperationId
                        LEFT JOIN operations destinationOperation
                            ON destinationOperation.id = transfer.destinationOperationId
                        WHERE sourceOperation.id IS NULL OR destinationOperation.id IS NULL
                           OR sourceOperation.workspaceId != transfer.sourceWorkspaceId
                           OR destinationOperation.workspaceId != transfer.destinationWorkspaceId
                    ) THEN 0 ELSE 1 END
                """.trimIndent())
                execSQL("DROP TABLE migration_workspace_guard")

                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_operations_workspaceId_id ON operations(workspaceId, id)")

                execSQL("""
                    CREATE TABLE purchase_lines_new (
                        id TEXT NOT NULL PRIMARY KEY,
                        workspaceId TEXT NOT NULL,
                        operationId TEXT NOT NULL,
                        productId TEXT NOT NULL,
                        quantityMilli INTEGER NOT NULL,
                        unitPriceMinor INTEGER NOT NULL,
                        lineTotalMinor INTEGER NOT NULL,
                        FOREIGN KEY(workspaceId, operationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(workspaceId, productId) REFERENCES products(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                """.trimIndent())
                execSQL("""
                    INSERT INTO purchase_lines_new
                        (id, workspaceId, operationId, productId, quantityMilli, unitPriceMinor, lineTotalMinor)
                    SELECT line.id, operation.workspaceId, line.operationId, line.productId,
                           line.quantityMilli, line.unitPriceMinor, line.lineTotalMinor
                    FROM purchase_lines line
                    INNER JOIN operations operation ON operation.id = line.operationId
                """.trimIndent())
                execSQL("DROP TABLE purchase_lines")
                execSQL("ALTER TABLE purchase_lines_new RENAME TO purchase_lines")
                execSQL("CREATE INDEX index_purchase_lines_workspaceId_operationId ON purchase_lines(workspaceId, operationId)")
                execSQL("CREATE INDEX index_purchase_lines_workspaceId_productId ON purchase_lines(workspaceId, productId)")

                execSQL("""
                    CREATE TABLE price_history_new (
                        id TEXT NOT NULL PRIMARY KEY,
                        workspaceId TEXT NOT NULL,
                        productId TEXT NOT NULL,
                        purchaseOperationId TEXT NOT NULL,
                        priceMinor INTEGER NOT NULL,
                        purchaseAt INTEGER NOT NULL,
                        recordedAt INTEGER NOT NULL,
                        FOREIGN KEY(workspaceId, productId) REFERENCES products(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(workspaceId, purchaseOperationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                execSQL("""
                    INSERT INTO price_history_new
                        (id, workspaceId, productId, purchaseOperationId, priceMinor, purchaseAt, recordedAt)
                    SELECT id, workspaceId, productId, purchaseOperationId, priceMinor, purchaseAt, recordedAt
                    FROM price_history
                """.trimIndent())
                execSQL("DROP TABLE price_history")
                execSQL("ALTER TABLE price_history_new RENAME TO price_history")
                execSQL("CREATE INDEX index_price_history_workspaceId_productId_purchaseAt ON price_history(workspaceId, productId, purchaseAt)")
                execSQL("CREATE INDEX index_price_history_productId ON price_history(productId)")
                execSQL("CREATE INDEX index_price_history_workspaceId_purchaseOperationId ON price_history(workspaceId, purchaseOperationId)")
                execSQL("CREATE UNIQUE INDEX index_price_history_purchaseOperationId_productId ON price_history(purchaseOperationId, productId)")

                execSQL("""
                    CREATE TABLE payment_allocations_new (
                        id TEXT NOT NULL PRIMARY KEY,
                        workspaceId TEXT NOT NULL,
                        paymentOperationId TEXT NOT NULL,
                        purchaseOperationId TEXT NOT NULL,
                        amountMinor INTEGER NOT NULL,
                        FOREIGN KEY(workspaceId, paymentOperationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(workspaceId, purchaseOperationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                """.trimIndent())
                execSQL("""
                    INSERT INTO payment_allocations_new
                        (id, workspaceId, paymentOperationId, purchaseOperationId, amountMinor)
                    SELECT allocation.id, payment.workspaceId, allocation.paymentOperationId,
                           allocation.purchaseOperationId, allocation.amountMinor
                    FROM payment_allocations allocation
                    INNER JOIN operations payment ON payment.id = allocation.paymentOperationId
                """.trimIndent())
                execSQL("DROP TABLE payment_allocations")
                execSQL("ALTER TABLE payment_allocations_new RENAME TO payment_allocations")
                execSQL("CREATE INDEX index_payment_allocations_workspaceId_paymentOperationId ON payment_allocations(workspaceId, paymentOperationId)")
                execSQL("CREATE INDEX index_payment_allocations_workspaceId_purchaseOperationId ON payment_allocations(workspaceId, purchaseOperationId)")

                // Rebuild transfers with composite workspace-operation foreign keys.
                execSQL("""
                    CREATE TABLE workspace_transfers_new (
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
                        FOREIGN KEY(sourceWorkspaceId, sourceOperationId)
                            REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(destinationWorkspaceId, destinationOperationId)
                            REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                execSQL("""
                    INSERT INTO workspace_transfers_new
                        (id, sourceWorkspaceId, destinationWorkspaceId, sourceOperationId,
                         destinationOperationId, amountMinor, occurredAt, createdAt, note)
                    SELECT id, sourceWorkspaceId, destinationWorkspaceId, sourceOperationId,
                           destinationOperationId, amountMinor, occurredAt, createdAt, note
                    FROM workspace_transfers
                """.trimIndent())
                execSQL("DROP TABLE workspace_transfers")
                execSQL("ALTER TABLE workspace_transfers_new RENAME TO workspace_transfers")
                execSQL("CREATE UNIQUE INDEX index_workspace_transfers_sourceOperationId ON workspace_transfers(sourceOperationId)")
                execSQL("CREATE UNIQUE INDEX index_workspace_transfers_destinationOperationId ON workspace_transfers(destinationOperationId)")
                execSQL("CREATE INDEX index_workspace_transfers_sourceWorkspaceId_sourceOperationId ON workspace_transfers(sourceWorkspaceId, sourceOperationId)")
                execSQL("CREATE INDEX index_workspace_transfers_destinationWorkspaceId_destinationOperationId ON workspace_transfers(destinationWorkspaceId, destinationOperationId)")
                execSQL("CREATE INDEX index_workspace_transfers_sourceWorkspaceId_occurredAt ON workspace_transfers(sourceWorkspaceId, occurredAt)")
                execSQL("CREATE INDEX index_workspace_transfers_destinationWorkspaceId_occurredAt ON workspace_transfers(destinationWorkspaceId, occurredAt)")
            }
        }


        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) =
                migrateStatements { sql -> db.execSQL(sql) }

            override fun migrate(connection: SQLiteConnection) =
                migrateStatements { sql -> connection.execSQL(sql) }

            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
                    CREATE TABLE stock_movements (
                        id TEXT NOT NULL PRIMARY KEY,
                        workspaceId TEXT NOT NULL,
                        productId TEXT NOT NULL,
                        quantityDeltaMilli INTEGER NOT NULL,
                        quantityBeforeMilli INTEGER NOT NULL,
                        quantityAfterMilli INTEGER NOT NULL,
                        movementType TEXT NOT NULL,
                        sourceOperationId TEXT,
                        sourceLineId TEXT,
                        reversalOfMovementId TEXT,
                        idempotencyKey TEXT NOT NULL,
                        occurredAt INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL,
                        note TEXT,
                        FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(workspaceId, productId) REFERENCES products(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(workspaceId, sourceOperationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT,
                        FOREIGN KEY(workspaceId, reversalOfMovementId) REFERENCES stock_movements(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                """.trimIndent())
                execSQL("CREATE INDEX index_stock_movements_workspaceId_productId_occurredAt_createdAt ON stock_movements(workspaceId, productId, occurredAt, createdAt)")
                execSQL("CREATE UNIQUE INDEX index_stock_movements_workspaceId_idempotencyKey ON stock_movements(workspaceId, idempotencyKey)")
                execSQL("CREATE UNIQUE INDEX index_stock_movements_workspaceId_id ON stock_movements(workspaceId, id)")
                execSQL("CREATE INDEX index_stock_movements_workspaceId_sourceOperationId ON stock_movements(workspaceId, sourceOperationId)")
                execSQL("CREATE INDEX index_stock_movements_workspaceId_sourceLineId ON stock_movements(workspaceId, sourceLineId)")
                execSQL("""
                    WITH ordered AS (
                        SELECT line.id AS lineId, line.workspaceId AS workspaceId,
                               line.productId AS productId, line.quantityMilli AS quantityMilli,
                               operation.id AS operationId, operation.occurredAt AS occurredAt,
                               operation.createdAt AS createdAt,
                               SUM(line.quantityMilli) OVER (
                                   PARTITION BY line.workspaceId, line.productId
                                   ORDER BY operation.occurredAt, operation.createdAt, line.id
                                   ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW
                               ) AS quantityAfterMilli
                        FROM purchase_lines line
                        INNER JOIN operations operation
                            ON operation.workspaceId = line.workspaceId
                           AND operation.id = line.operationId
                        WHERE operation.operationType = 'PURCHASE'
                          AND operation.isVoided = 0
                          AND line.quantityMilli > 0
                    )
                    INSERT INTO stock_movements (
                        id, workspaceId, productId, quantityDeltaMilli,
                        quantityBeforeMilli, quantityAfterMilli, movementType,
                        sourceOperationId, sourceLineId, reversalOfMovementId,
                        idempotencyKey, occurredAt, createdAt, note
                    )
                    SELECT 'legacy-purchase-' || lineId, workspaceId, productId,
                           quantityMilli, quantityAfterMilli - quantityMilli,
                           quantityAfterMilli, 'PURCHASE', operationId, lineId,
                           NULL, 'purchase:' || lineId, occurredAt, createdAt,
                           'Backfilled from verified historical purchase line'
                    FROM ordered
                """.trimIndent())
            }
        }
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) = migrateStatements { sql -> db.execSQL(sql) }
            override fun migrate(connection: SQLiteConnection) = migrateStatements { sql -> connection.execSQL(sql) }
            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
                    CREATE TABLE purchase_requests (
                        workspaceId TEXT NOT NULL,
                        requestId TEXT NOT NULL,
                        operationId TEXT NOT NULL,
                        payloadFingerprint TEXT NOT NULL,
                        PRIMARY KEY(workspaceId, requestId),
                        FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(workspaceId, operationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                execSQL("CREATE UNIQUE INDEX index_purchase_requests_workspaceId_operationId ON purchase_requests(workspaceId, operationId)")
            }
        }


        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) = migrateStatements { sql -> db.execSQL(sql) }
            override fun migrate(connection: SQLiteConnection) = migrateStatements { sql -> connection.execSQL(sql) }
            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
                    CREATE TABLE IF NOT EXISTS sale_lines (
                        id TEXT NOT NULL PRIMARY KEY,
                        workspaceId TEXT NOT NULL,
                        operationId TEXT NOT NULL,
                        productId TEXT NOT NULL,
                        quantityMilli INTEGER NOT NULL,
                        unitPriceMinor INTEGER NOT NULL,
                        lineTotalMinor INTEGER NOT NULL,
                        FOREIGN KEY(workspaceId, operationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(workspaceId, productId) REFERENCES products(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE RESTRICT
                    )
                """.trimIndent())
                execSQL("CREATE INDEX IF NOT EXISTS index_sale_lines_workspaceId_operationId ON sale_lines(workspaceId, operationId)")
                execSQL("CREATE INDEX IF NOT EXISTS index_sale_lines_workspaceId_productId ON sale_lines(workspaceId, productId)")
                execSQL("""
                    CREATE TABLE IF NOT EXISTS sale_requests (
                        workspaceId TEXT NOT NULL,
                        requestId TEXT NOT NULL,
                        operationId TEXT NOT NULL,
                        payloadFingerprint TEXT NOT NULL,
                        customerName TEXT,
                        PRIMARY KEY(workspaceId, requestId),
                        FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(workspaceId, operationId) REFERENCES operations(workspaceId, id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sale_requests_workspaceId_operationId ON sale_requests(workspaceId, operationId)")
            }
        }


        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) = migrateStatements { sql -> db.execSQL(sql) }
            override fun migrate(connection: SQLiteConnection) = migrateStatements { sql -> connection.execSQL(sql) }
            private fun migrateStatements(execSQL: (String) -> Unit) {
                execSQL("""
                    CREATE TABLE IF NOT EXISTS sale_drafts (
                        workspaceId TEXT NOT NULL PRIMARY KEY,
                        requestId TEXT NOT NULL,
                        customerName TEXT NOT NULL,
                        note TEXT NOT NULL,
                        linesPayload TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        FOREIGN KEY(workspaceId) REFERENCES workspaces(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
            }
        }

    }
}