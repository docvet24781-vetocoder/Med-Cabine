package com.medcabine.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [WorkspaceEntity::class], version = 1, exportSchema = true)
abstract class MedCabineDatabase : RoomDatabase() {
    abstract fun workspaceDao(): WorkspaceDao
}
