package com.medcabine.app.data.backup

import java.io.IOException

/**
 * A persistence write failed after some filesystem work. A read-back may reveal the
 * requested bytes, but that alone does not prove the directory entry survived a crash.
 * Only [durabilityConfirmed] means the containing-directory fsync completed.
 */
internal class DurablePersistenceWriteException(
    message: String,
    val durabilityConfirmed: Boolean,
    cause: Exception
) : IOException(message, cause)
