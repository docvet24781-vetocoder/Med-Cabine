package com.medcabine.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/**
 * Single production Room configuration. Tests use this factory as well so migration,
 * lifecycle and runtime-driver coverage exercise the exact application database setup.
 */
object MedCabineDatabaseFactory {
    const val DATABASE_NAME = "med-cabine.db"

    fun create(
        context: Context,
        databaseName: String = DATABASE_NAME
    ): MedCabineDatabase {
        require(databaseName.isNotBlank()) { "Database name is required." }
        return Room.databaseBuilder(
            context.applicationContext,
            MedCabineDatabase::class.java,
            databaseName
        )
            .setDriver(BundledSQLiteDriver())
            .addMigrations(
                MedCabineDatabase.MIGRATION_1_2,
                MedCabineDatabase.MIGRATION_2_3,
                MedCabineDatabase.MIGRATION_3_4,
                MedCabineDatabase.MIGRATION_4_5,
                MedCabineDatabase.MIGRATION_5_6,
                MedCabineDatabase.MIGRATION_6_7,
                MedCabineDatabase.MIGRATION_7_8,
                MedCabineDatabase.MIGRATION_8_9,
                MedCabineDatabase.MIGRATION_9_10,
                MedCabineDatabase.MIGRATION_10_11,
                MedCabineDatabase.MIGRATION_11_12
            )
            .build()
    }
}