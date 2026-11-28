package com.overthinker.bot.hardware.sensors

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PhoneBatteryState(
    val percentage: Int? = null,
    val charging: Boolean? = null,
    val lowWarning: Boolean = false,
    val warningThreshold: Int = DEFAULT_WARNING_THRESHOLD
) {
    companion object {
        const val DEFAULT_WARNING_THRESHOLD = 20
    }
}

class PhoneBatteryMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private val preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        PhoneBatteryState(
            warningThreshold = preferences.getInt(
                PREF_WARNING_THRESHOLD,
                PhoneBatteryState.DEFAULT_WARNING_THRESHOLD
            )
        )
    )
    val state: StateFlow<PhoneBatteryState> = _state.asStateFlow()
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            update(intent)
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = appContext.registerReceiver(null, filter)
        update(sticky)
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registered = true
    }

    fun stop() {
        if (!registered) return
        appContext.unregisterReceiver(receiver)
        registered = false
    }

    fun setWarningThreshold(threshold: Int) {
        val clamped = threshold.coerceIn(MIN_WARNING_THRESHOLD, MAX_WARNING_THRESHOLD)
        preferences.edit().putInt(PREF_WARNING_THRESHOLD, clamped).apply()
        _state.value = _state.value.copy(
            warningThreshold = clamped,
            lowWarning = _state.value.percentage?.let { it <= clamped } == true &&
                _state.value.charging != true
        )
    }

    private fun update(intent: Intent?) {
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val capacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val percentage = when {
            capacity in 0..100 -> capacity
            level >= 0 && scale > 0 -> (level * 100 / scale).coerceIn(0, 100)
            else -> null
        }
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING,
            BatteryManager.BATTERY_STATUS_FULL -> true
            BatteryManager.BATTERY_STATUS_DISCHARGING,
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> false
            else -> null
        }
        val threshold = _state.value.warningThreshold
        _state.value = PhoneBatteryState(
            percentage = percentage,
            charging = charging,
            lowWarning = percentage?.let { it <= threshold } == true && charging != true,
            warningThreshold = threshold
        )
    }

    companion object {
        private const val PREFERENCES_NAME = "overthinker_phone_battery"
        private const val PREF_WARNING_THRESHOLD = "low_warning_threshold"
        private const val MIN_WARNING_THRESHOLD = 5
        private const val MAX_WARNING_THRESHOLD = 50
    }
}
