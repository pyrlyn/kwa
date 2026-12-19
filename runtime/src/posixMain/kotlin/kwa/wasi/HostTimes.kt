@file:OptIn(ExperimentalForeignApi::class)

package kwa.wasi

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import platform.posix.timespec

internal const val NANOSECONDS_PER_SECOND = 1_000_000_000L

/** The two `timespec` values `utimensat` and `futimens` take: access, then modification. */
internal const val TIME_COUNT = 2

/**
 * Fills a `timespec` for `utimensat`/`futimens`. [now] and [omit] are the platform's `UTIME_NOW`
 * and `UTIME_OMIT`, which go in `tv_nsec`.
 */
internal fun timespec.set(
    change: TimeChange,
    now: Long,
    omit: Long,
) {
    when (change) {
        TimeChange.Keep -> {
            tv_sec = 0
            tv_nsec = omit.convert()
        }

        TimeChange.Now -> {
            tv_sec = 0
            tv_nsec = now.convert()
        }

        is TimeChange.At -> {
            tv_sec = (change.nanoseconds / NANOSECONDS_PER_SECOND).convert()
            tv_nsec = (change.nanoseconds % NANOSECONDS_PER_SECOND).convert()
        }
    }
}
