package com.simoneluconi.btcarkey.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simoneluconi.btcarkey.R
import com.simoneluconi.btcarkey.history.OpAction
import com.simoneluconi.btcarkey.history.OpOutcome
import com.simoneluconi.btcarkey.history.OpRecord
import com.simoneluconi.btcarkey.history.OpSource
import com.simoneluconi.btcarkey.history.OpWhy
import com.simoneluconi.btcarkey.ui.theme.LocalAppColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun HistoryScreen() {
    val nav = LocalActions.current
    val colors = LocalAppColors.current
    val records by nav.app.history.records.collectAsStateWithLifecycle()
    val devices by nav.app.store.devices.collectAsStateWithLifecycle()
    val names = remember(devices) { devices.associate { it.serial to it.name } }
    val showName = names.size > 1
    var clearing by remember { mutableStateOf(false) }
    val time = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss") }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(AppIcons.Back, stringResource(R.string.back), onClick = nav.back)
            Spacer(Modifier.width(10.dp))
            Label(stringResource(R.string.history_title), Modifier.weight(1f), size = 24.sp, weight = FontWeight.ExtraBold, maxLines = 1)
            if (records.isNotEmpty()) {
                RoundIconButton(AppIcons.Trash, stringResource(R.string.history_clear)) { clearing = true }
            }
        }
        if (records.isEmpty()) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Card {
                    Label(stringResource(R.string.history_empty), color = colors.text2)
                }
                Label(stringResource(R.string.history_hint), size = 13.sp, color = colors.text2)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Label(stringResource(R.string.history_hint), Modifier.padding(bottom = 2.dp), size = 13.sp, color = colors.text2)
                }
                itemsIndexed(records, key = { index, record -> "${record.at}-$index" }) { _, record ->
                    HistoryRow(record, if (showName) names[record.serial] else null, time)
                }
                item { Spacer(Modifier.padding(bottom = 22.dp)) }
            }
        }
    }

    if (clearing) {
        ConfirmDialog(
            title = stringResource(R.string.history_clear_title),
            message = stringResource(R.string.history_clear_message),
            confirm = stringResource(R.string.history_clear),
            cancel = stringResource(R.string.cancel),
            danger = true,
            onDismiss = { clearing = false },
        ) { nav.app.history.clear() }
    }
}

@Composable
private fun HistoryRow(record: OpRecord, name: String?, time: DateTimeFormatter) {
    val colors = LocalAppColors.current
    val noted = record.outcome == OpOutcome.NOTED
    val resultColor = when (record.outcome) {
        OpOutcome.DONE -> colors.good
        OpOutcome.UNCONFIRMED -> colors.warn
        OpOutcome.FAILED -> colors.bad
        OpOutcome.NOTED -> colors.text2
    }
    val whenText = Instant.ofEpochMilli(record.at).atZone(ZoneId.systemDefault()).format(time)
    val who = stringResource(sourceText(record.source))
    val where = if (name.isNullOrBlank()) who else "$who · $name"
    val trailing = if (noted) stringResource(presenceText(record.why)) else stringResource(outcomeText(record.outcome))
    Card(padding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(colors.surface2), contentAlignment = Alignment.Center) {
                Icon(actionIcon(record.action), colors.accent, size = 18.dp)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(stringResource(actionTitle(record.action)), Modifier.weight(1f), weight = FontWeight.Bold, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    Label(trailing, color = resultColor, weight = FontWeight.Bold, maxLines = 1)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(where, Modifier.weight(1f), size = 13.sp, color = colors.text2, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    Label(whenText, size = 13.sp, color = colors.text2, tabular = true, maxLines = 1)
                }
                if (!noted) record.why?.let { Label(stringResource(whyText(it)), size = 13.sp, color = resultColor, maxLines = 2) }
            }
        }
    }
}

private fun actionIcon(action: OpAction): ImageVector = when (action) {
    OpAction.UNLOCK -> AppIcons.Unlock
    OpAction.LOCK -> AppIcons.Lock
    OpAction.APPEARED -> AppIcons.Arrive
    OpAction.LEFT -> AppIcons.Leave
}

private fun actionTitle(action: OpAction): Int = when (action) {
    OpAction.UNLOCK -> R.string.action_unlock
    OpAction.LOCK -> R.string.action_lock
    OpAction.APPEARED -> R.string.history_appeared
    OpAction.LEFT -> R.string.history_left
}

private fun sourceText(source: OpSource): Int = when (source) {
    OpSource.MANUAL -> R.string.history_source_manual
    OpSource.COMFORT -> R.string.history_source_comfort
    OpSource.SYSTEM -> R.string.history_source_system
}

private fun outcomeText(outcome: OpOutcome): Int = when (outcome) {
    OpOutcome.DONE -> R.string.history_result_done
    OpOutcome.UNCONFIRMED -> R.string.history_result_unconfirmed
    OpOutcome.FAILED -> R.string.history_result_failed
    OpOutcome.NOTED -> R.string.history_source_system
}

private fun presenceText(why: OpWhy?): Int = when (why) {
    OpWhy.STARTED -> R.string.history_presence_started
    OpWhy.ENDED -> R.string.history_presence_ended
    OpWhy.STILL_RESTING -> R.string.history_presence_resting
    OpWhy.STILL_OPEN -> R.string.history_presence_still_open
    OpWhy.PAUSED -> R.string.history_presence_paused
    OpWhy.SUSPENDED -> R.string.history_presence_suspended
    else -> R.string.history_source_system
}

private fun whyText(why: OpWhy): Int = when (why) {
    OpWhy.BUSY -> R.string.history_why_busy
    OpWhy.NOT_CONNECTED -> R.string.history_why_offline
    OpWhy.DISCONNECTED -> R.string.history_why_disconnected
    OpWhy.REFUSED -> R.string.history_why_refused
    OpWhy.LINK_LOST -> R.string.history_why_link_lost
    else -> presenceText(why)
}
