package com.simoneluconi.btcarkey.battery

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.simoneluconi.btcarkey.EventLog
import com.simoneluconi.btcarkey.MainActivity
import com.simoneluconi.btcarkey.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Tells the driver to charge the box before it runs low. Checked after each battery reading
 * (a connection), so no timer runs: a box nobody connects to isn't being used either.
 */
object BatteryReminder {
    private const val CHANNEL = "box_battery"
    private const val ID_BASE = 40

    fun check(context: Context, history: BatteryHistory, serial: String, name: String) {
        val forecast = BatteryForecast.forecast(history.of(serial), history.lowPercent.value) ?: return
        val now = System.currentTimeMillis()
        EventLog.log(
            "Battery: ${forecast.latest.percent}% ${forecast.latest.voltageMv ?: "-"} mV, " +
                "estimate ${forecast.estimatedPercent?.let { "$it% by voltage (calibrated down to ${forecast.calibratedTo}%)" } ?: "by box steps"}, " +
                "${forecast.ratePerDay?.let { "%.1f%%/day".format(it) } ?: "no rate yet"}, " +
                "${forecast.lowPercent}% around ${forecast.lowAt?.let(::isoDate) ?: "-"}"
        )
        val stage = BatteryForecast.stage(forecast, now)
        if (!BatteryForecast.shouldRemind(stage, forecast, history.reminded(serial))) return
        history.setReminded(serial, BatteryForecast.Reminded(forecast.dischargeStart, stage, forecast.lowPercent))
        val rate = forecast.ratePerDay?.let { "%.1f%%/day".format(it) } ?: "no rate yet"
        EventLog.log("Battery: reminding ($stage), ${forecast.latest.percent}%, $rate, ${forecast.lowPercent}% around ${forecast.lowAt?.let(::isoDate) ?: "-"}")
        show(context, serial, name, stage, forecast)
    }

    private fun show(context: Context, serial: String, name: String, stage: BatteryForecast.Stage, forecast: BatteryForecast.Forecast) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.battery_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.battery_channel_description)
            }
        )
        val title = context.getString(R.string.battery_remind_title, name)
        val text = when {
            stage == BatteryForecast.Stage.LOW ->
                context.getString(R.string.battery_remind_low, forecast.latest.percent)
            else -> context.getString(
                R.string.battery_remind_soon, forecast.latest.percent, forecast.lowPercent,
                forecast.lowAt?.let { localDate(it) } ?: "",
            )
        }
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Without the notification permission this is silently dropped; the home screen still shows it
        runCatching { manager.notify(ID_BASE + (serial.hashCode() and 0xff), notification) }
            .onFailure { EventLog.log("Battery: couldn't show the reminder (${it.javaClass.simpleName})") }
    }

    fun localDate(at: Long): String =
        Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

    private fun isoDate(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toString()
}
