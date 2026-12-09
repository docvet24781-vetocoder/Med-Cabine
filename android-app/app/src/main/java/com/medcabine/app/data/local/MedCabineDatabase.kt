package com.medcabine.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [WorkspaceEntity::class, ProductEntity::class, PriceHistoryEntity::class],
    version = 2,
    exportSchema = true
)
abstract class MedCabineDatabase : RoomDatabase() {
    abstract fun workspaceDao(): WorkspaceDao
    abstract fun productDao(): ProductDao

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
    }
}
