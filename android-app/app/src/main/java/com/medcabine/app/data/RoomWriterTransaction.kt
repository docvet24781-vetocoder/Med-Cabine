package com.medcabine.app.data

import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection

/**
 * Runs related DAO writes atomically through Room's configured driver-backed writer connection.
 * Every DAO operation in the block participates in the same immediate Room transaction.
 */
internal suspend fun <T> RoomDatabase.withWriterTransaction(
    block: suspend () -> T
): T = useWriterConnection { transactor ->
    transactor.immediateTransaction {
        block()
    }
}
