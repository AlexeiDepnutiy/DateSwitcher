package com.example.dateswitcher

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class ClockRecovery(private val context: Context) {
    private val saved = context.getSharedPreferences("clock_recovery", Context.MODE_PRIVATE)
    val pending get() = saved.contains("wall")
    val wasAutomatic get() = saved.getBoolean("automatic", true)
    val sameBoot get() = saved.getInt("boot", -1) == bootCount && bootCount >= 0
    val automatic get() = Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME, 1) != 0
    private val bootCount get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    fun remember(): Boolean = saved.edit()
        .putLong("wall", System.currentTimeMillis())
        .putLong("elapsed", SystemClock.elapsedRealtime())
        .putInt("boot", bootCount)
        .putBoolean("automatic", automatic)
        .commit()

    fun expectedDate(): LocalDate {
        networkDate()?.let { return it }
        val elapsed = if (sameBoot) {
            (SystemClock.elapsedRealtime() - saved.getLong("elapsed", 0L)).coerceAtLeast(0L)
        } else 0L
        return Instant.ofEpochMilli(saved.getLong("wall", System.currentTimeMillis()) + elapsed)
            .atZone(ZoneId.systemDefault()).toLocalDate()
    }

    fun networkDate(): LocalDate? {
        if (Build.VERSION.SDK_INT < 33) return null
        return runCatching { LocalDate.now(SystemClock.currentNetworkTimeClock().withZone(ZoneId.systemDefault())) }
            .getOrNull()
    }

    fun isCurrentDate(actual: LocalDate): Boolean = actual == expectedDate()

    fun clear(): Boolean = saved.edit().clear().commit()
}
