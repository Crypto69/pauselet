package com.pauselet.pauselet.delivery

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import java.time.Duration

/**
 * Tells a clock that was moved from one that was merely corrected. The time
 * since the phone started runs on through both, so the gap between it and the
 * clock says how far the clock has moved.
 */
class ClockWatch(private val context: Context) {
    /** Where the clock stood against the time since start number [boot]. */
    data class Reading(val boot: Int, val gapMillis: Long) {
        /**
         * How far the clock was moved, or zero for a correction. Without an
         * [earlier] reading from the same start there is nothing to go by, and
         * delivering late is better than not at all.
         */
        fun movementSince(earlier: Reading?): Duration {
            if (earlier?.boot != boot) return Duration.ZERO
            val moved = Duration.ofMillis(gapMillis - earlier.gapMillis)
            return if (moved.abs() > tolerance) moved else Duration.ZERO
        }
    }

    private val memory = context.getSharedPreferences("clock", Context.MODE_PRIVATE)

    private val now: Reading
        get() = Reading(
            boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0),
            gapMillis = System.currentTimeMillis() - SystemClock.elapsedRealtime(),
        )

    private var last: Reading?
        get() = if (KEY_GAP in memory) {
            Reading(memory.getInt(KEY_BOOT, 0), memory.getLong(KEY_GAP, 0))
        } else {
            null
        }
        set(value) = memory.edit {
            putInt(KEY_BOOT, value?.boot ?: 0)
            putLong(KEY_GAP, value?.gapMillis ?: 0)
        }

    /** Takes the first reading since the phone started, if there is none yet. */
    fun start() {
        val now = now
        if (last?.boot != now.boot) last = now
    }

    /**
     * How far the clock was moved since the last reading, which this replaces.
     * Android says that the time changed for a correction by a second as well,
     * and for a switch to 24 hours; those come out as zero.
     */
    fun movement(): Duration {
        val now = now
        return now.movementSince(last).also { last = now }
    }

    private companion object {
        const val KEY_BOOT = "boot"
        const val KEY_GAP = "gap"

        /** Below the two minutes after which a backlog is written off. */
        val tolerance: Duration = Duration.ofMinutes(1)
    }
}
