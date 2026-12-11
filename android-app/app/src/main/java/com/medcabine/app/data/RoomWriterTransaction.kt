package com.medcabine.app.data

import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection

/**
 * Runs related DAO writes atomically through Room's driver-backed writer connection.
 *
 * Room 2.8 supports this API while still in SupportSQLite compatibility mode, so
 * repositories can move to the driver API before the production builder calls setDriver().
 */
internal suspend fun <T> RoomDatabase.withWriterTransaction(
    block: suspend () -> T
): T = useWriterConnection { transactor ->
    transactor.immediateTransaction {
        block()
    }
}
