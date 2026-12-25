package com.simoneluconi.btcarkey.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simoneluconi.btcarkey.R
import com.simoneluconi.btcarkey.battery.BatteryForecast
import com.simoneluconi.btcarkey.battery.BatteryReminder
import com.simoneluconi.btcarkey.battery.BatterySample
import com.simoneluconi.btcarkey.ui.theme.LocalAppColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/** The box's battery over time: the last reading, how fast it drops, when to charge. */
@Composable
fun BatteryScreen(serial: String) {
    val app = LocalActions.current.app
    val colors = LocalAppColors.current
    val all by app.battery.samples.collectAsStateWithLifecycle()
    val lowPercent by app.battery.lowPercent.collectAsStateWithLifecycle()
    val samples = remember(all, serial) { all.filter { it.serial == serial } }
    val forecast = remember(samples, lowPercent) { BatteryForecast.forecast(samples, lowPercent) }
    val zone = remember { ZoneId.systemDefault() }
    val days = remember(samples) { BatteryForecast.daily(samples, zone) }
    val now = System.currentTimeMillis()
    val time = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm") }
    val dayFormat = remember { DateTimeFormatter.ofPattern("MM-dd") }

    ScreenScaffold(stringResource(R.string.battery_title)) {
        if (forecast == null) {
            Card { Label(stringResource(R.string.battery_empty), color = colors.text2) }
            LowPercentCard(lowPercent) { app.battery.setLowPercent(it) }
            Label(stringResource(R.string.battery_hint), size = 13.sp, color = colors.text2)
            return@ScreenScaffold
        }
        val stage = BatteryForecast.stage(forecast, now)
        val tone = when (stage) {
            BatteryForecast.Stage.LOW -> colors.bad
            BatteryForecast.Stage.SOON -> colors.warn
            BatteryForecast.Stage.NONE -> colors.good
        }
        Card(color = if (stage == BatteryForecast.Stage.NONE) colors.surface else colors.soft(tone)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Battery, tone, size = 28.dp)
                Spacer(Modifier.width(10.dp))
                Label("${forecast.latest.percent}%", size = 32.sp, weight = FontWeight.ExtraBold, color = tone, tabular = true)
                forecast.latest.voltageMv?.let {
                    Spacer(Modifier.width(10.dp))
                    Label("%.3f V".format(it / 1000f), size = 15.sp, color = colors.text2, tabular = true)
                }
            }
            Spacer(Modifier.height(4.dp))
            Label(stringResource(R.string.battery_read_at, at(forecast.latest.at, zone, time)), size = 13.sp, color = colors.text2)
            Spacer(Modifier.height(10.dp))
            Label(outlook(forecast, now), weight = FontWeight.Bold, color = if (stage == BatteryForecast.Stage.NONE) colors.text else tone)
        }

        Card {
            forecast.estimatedPercent?.let {
                InfoRow(stringResource(R.string.battery_estimate), stringResource(R.string.battery_estimate_value, it))
                Hairline()
            }
            InfoRow(stringResource(R.string.battery_rate), forecast.ratePerDay?.let { "%.1f%%".format(it) } ?: "—")
            Hairline()
            InfoRow(stringResource(R.string.battery_low_at, forecast.lowPercent), forecast.lowAt?.let(BatteryReminder::localDate) ?: "—")
            Hairline()
            InfoRow(stringResource(R.string.battery_empty_at), forecast.emptyAt?.let(BatteryReminder::localDate) ?: "—")
            Hairline()
            InfoRow(stringResource(R.string.battery_since), at(forecast.dischargeStart, zone, time))
            Hairline()
            InfoRow(stringResource(R.string.battery_readings), samples.size.toString())
            forecast.calibratedTo?.takeIf { it > forecast.lowPercent }?.let {
                Spacer(Modifier.height(6.dp))
                Label(stringResource(R.string.battery_uncalibrated, it), size = 13.sp, color = colors.text2)
            }
        }

        LowPercentCard(lowPercent) { app.battery.setLowPercent(it) }

        SectionTitle(stringResource(R.string.battery_chart))
        Card {
            BatteryChart(samples, forecast, now)
            Spacer(Modifier.height(6.dp))
            Row {
                val shown = chartSamples(samples, now)
                Label(at(shown.first().at, zone, dayFormat), Modifier.weight(1f), size = 12.sp, color = colors.text2, tabular = true)
                Label(at(chartEnd(forecast, now), zone, dayFormat), size = 12.sp, color = colors.text2, tabular = true)
            }
            Spacer(Modifier.height(6.dp))
            Label(stringResource(R.string.battery_chart_hint, forecast.lowPercent), size = 13.sp, color = colors.text2)
        }

        SectionTitle(stringResource(R.string.battery_days))
        Card(padding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
            days.take(MAX_DAYS).forEachIndexed { i, day ->
                if (i > 0) Hairline()
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(day.date.toString(), Modifier.weight(1f), color = colors.text2, tabular = true, maxLines = 1)
                    val range = if (day.minPercent == day.maxPercent) "${day.minPercent}%" else "${day.minPercent}–${day.maxPercent}%"
                    Label(range, weight = FontWeight.Bold, tabular = true, maxLines = 1)
                    Spacer(Modifier.width(12.dp))
                    Label(
                        stringResource(R.string.battery_day_detail, day.lastVoltageMv?.let { "%.2f V".format(it / 1000f) } ?: "—", day.readings),
                        size = 13.sp, color = colors.text2, tabular = true, maxLines = 1,
                    )
                }
            }
        }
        Label(stringResource(R.string.battery_hint), size = 13.sp, color = colors.text2)
    }
}

/** The level the charge reminder is about, in the box's 10% steps. */
@Composable
private fun LowPercentCard(selected: Int, onSelect: (Int) -> Unit) {
    val colors = LocalAppColors.current
    Card {
        Label(stringResource(R.string.battery_low_setting), weight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BatteryForecast.LOW_CHOICES.forEach { percent ->
                Chip("$percent%", percent == selected) { onSelect(percent) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Label(stringResource(R.string.battery_low_setting_hint, selected), size = 13.sp, color = colors.text2)
    }
}

@Composable
private fun outlook(forecast: BatteryForecast.Forecast, now: Long): String {
    val low = forecast.lowPercent
    return when {
        forecast.latest.percent <= low -> stringResource(R.string.battery_outlook_low, forecast.latest.percent)
        forecast.ratePerDay == null -> stringResource(R.string.battery_outlook_learning)
        forecast.lowAt == null -> stringResource(R.string.battery_outlook_stable)
        else -> {
            val days = ceil((forecast.lowAt - now).coerceAtLeast(0) / DAY_MS.toDouble()).toInt()
            stringResource(R.string.battery_outlook_days, low, BatteryReminder.localDate(forecast.lowAt), days)
        }
    }
}

/** The readings in the chart: the fit window, never fewer than the last one. */
private fun chartSamples(samples: List<BatterySample>, now: Long): List<BatterySample> {
    val recent = samples.filter { now - it.at <= BatteryForecast.FIT_WINDOW_MS }
    return recent.ifEmpty { listOf(samples.last()) }
}

/** Where the chart's time axis ends: today, or the day it reaches the low level if that comes within two weeks. */
private fun chartEnd(forecast: BatteryForecast.Forecast, now: Long): Long {
    val end = maxOf(now, forecast.latest.at)
    val low = forecast.lowAt ?: return end
    return if (low > end && low - end <= CHART_AHEAD_MS) low else end
}

/** Readings as dots and a line, the low level dashed, and the estimate dashed to where it gets there. */
@Composable
private fun BatteryChart(samples: List<BatterySample>, forecast: BatteryForecast.Forecast, now: Long) {
    val colors = LocalAppColors.current
    val shown = chartSamples(samples, now)
    val start = shown.first().at
    val end = chartEnd(forecast, now).coerceAtLeast(start + 60 * 60_000L)
    val accent = colors.accent
    val warn = colors.warn
    val line = colors.line
    Canvas(Modifier.fillMaxWidth().height(160.dp)) {
        val w = size.width
        val h = size.height
        fun x(t: Long) = (t - start).toFloat() / (end - start) * w
        fun y(p: Double) = (h - (p / 100.0 * h)).toFloat()
        val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
        for (p in listOf(0, 50, 100)) drawLine(line, Offset(0f, y(p.toDouble())), Offset(w, y(p.toDouble())), 1.dp.toPx())
        val lowY = y(forecast.lowPercent.toDouble())
        drawLine(warn, Offset(0f, lowY), Offset(w, lowY), 1.5.dp.toPx(), pathEffect = dash)
        val path = Path()
        shown.forEachIndexed { i, s ->
            val px = x(s.at)
            val py = y(s.percent.toDouble())
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        shown.forEach { drawCircle(accent, 3.dp.toPx(), Offset(x(it.at), y(it.percent.toDouble()))) }
        val rate = forecast.ratePerDay
        val low = forecast.lowAt
        if (rate != null && low != null && low > forecast.latest.at) {
            // The estimate's level at the last reading, then down to the low line
            val lastLevel = forecast.lowPercent + rate * (low - forecast.latest.at) / DAY_MS
            val endT = minOf(low, end)
            val endLevel = lastLevel - rate * (endT - forecast.latest.at) / DAY_MS
            drawLine(
                warn.copy(alpha = 0.8f), Offset(x(forecast.latest.at), y(lastLevel)), Offset(x(endT), y(endLevel)),
                2.dp.toPx(), pathEffect = dash, cap = StrokeCap.Round,
            )
        }
    }
}

private fun at(millis: Long, zone: ZoneId, format: DateTimeFormatter): String =
    Instant.ofEpochMilli(millis).atZone(zone).format(format)

private const val DAY_MS = 24 * 60 * 60_000L
private const val CHART_AHEAD_MS = 14 * DAY_MS
private const val MAX_DAYS = 60
