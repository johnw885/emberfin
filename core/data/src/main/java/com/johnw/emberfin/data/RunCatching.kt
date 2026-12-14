package com.johnw.emberfin.data

import kotlin.coroutines.cancellation.CancellationException

/**
 * [runCatching] for coroutine code: any failure becomes a [Result], except cancellation, which is
 * rethrown so a cancelled job (or an expired `withTimeout`) actually stops instead of carrying on
 * with a "failed" result.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
