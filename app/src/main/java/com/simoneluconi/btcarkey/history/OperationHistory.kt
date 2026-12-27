package com.simoneluconi.btcarkey.history

import android.content.Context
import androidx.core.content.edit
import com.simoneluconi.btcarkey.link.CommandResult
import com.simoneluconi.btcarkey.protocol.CarCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Who asked for the lock or unlock, or the system reporting range. */
enum class OpSource { MANUAL, COMFORT, SYSTEM }

enum class OpAction { UNLOCK, LOCK, APPEARED, LEFT }

enum class OpOutcome { DONE, UNCONFIRMED, FAILED, NOTED }

/**
 * Why a lock or unlock failed, or what the app did with a system range report.
 * The last six apply only to [OpAction.APPEARED] and [OpAction.LEFT].
 */
enum class OpWhy {
    BUSY, NOT_CONNECTED, DISCONNECTED, REFUSED, LINK_LOST,
    STARTED, ENDED, STILL_RESTING, STILL_OPEN, PAUSED, SUSPENDED,
}

/**
 * One lock or unlock this phone carried out, or one system report that the car
 * came into range or left it. The diagnostic log is a different record.
 */
data class OpRecord(
    val at: Long,
    val action: OpAction,
    val source: OpSource,
    val outcome: OpOutcome,
    val serial: String,
    val why: OpWhy? = null,
)

/**
 * Unlock, lock, comfort-entry results, and the system's in-range and out-of-range
 * reports, newest first. Comfort entry here is the phone's smart unlock: the box's
 * own distance lock never reports each action. Reports while the phone is already
 * linked stay out: the system repeats those and they are not a real arrival or departure.
 */
class OperationHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _records = MutableStateFlow(load())

    /** Newest first. */
    val records: StateFlow<List<OpRecord>> = _records.asStateFlow()

    /** Keeps unlock and lock. Other commands stay out of this list. */
    fun record(result: CommandResult, source: OpSource, serial: String?) {
        add(from(result, source, serial, System.currentTimeMillis()) ?: return)
    }

    /** Comfort entry meant to lock, and the link was already gone, so no command was sent. */
    fun recordMissedComfortLock(serial: String?) {
        add(OpRecord(System.currentTimeMillis(), OpAction.LOCK, OpSource.COMFORT, OpOutcome.FAILED, serial.orEmpty(), OpWhy.LINK_LOST))
    }

    /**
     * The system told the app the car came into range or left it, and the app did not
     * ignore the report. [note] is what the app did with it.
     */
    fun recordPresence(serial: String, appeared: Boolean, note: OpWhy) {
        add(presence(serial, appeared, note, System.currentTimeMillis()))
    }

    fun clear() {
        synchronized(this) {
            prefs.edit { remove(KEY) }
            _records.value = emptyList()
        }
    }

    private fun add(record: OpRecord) {
        synchronized(this) {
            val next = accept(_records.value, record)
            prefs.edit { putString(KEY, next.joinToString("\n", transform = ::encode)) }
            _records.value = next
        }
    }

    private fun load(): List<OpRecord> =
        prefs.getString(KEY, null)?.lineSequence()?.mapNotNull(::decode)?.toList().orEmpty()

    companion object {
        private const val PREFS = "operation_history"
        private const val KEY = "records"
        /** Range reports can come by the hundred in a day: each kind has its own room. */
        const val MAX_COMMANDS = 300
        const val MAX_REPORTS = 200

        fun accept(existing: List<OpRecord>, record: OpRecord): List<OpRecord> {
            var commands = 0
            var reports = 0
            return (listOf(record) + existing).filter {
                if (it.source == OpSource.SYSTEM) ++reports <= MAX_REPORTS else ++commands <= MAX_COMMANDS
            }
        }

        fun encode(record: OpRecord): String =
            listOf(record.at.toString(), record.action.name, record.source.name, record.outcome.name, record.serial, record.why?.name.orEmpty())
                .joinToString("|")

        fun decode(line: String): OpRecord? {
            val parts = line.split("|")
            if (parts.size != 6) return null
            val at = parts[0].toLongOrNull() ?: return null
            val action = enumOrNull<OpAction>(parts[1]) ?: return null
            val source = enumOrNull<OpSource>(parts[2]) ?: return null
            val outcome = enumOrNull<OpOutcome>(parts[3]) ?: return null
            val why = parts[5].takeIf { it.isNotEmpty() }?.let { enumOrNull<OpWhy>(it) ?: return null }
            return OpRecord(at, action, source, outcome, parts[4], why)
        }

        /** A system range report, in the same list as unlock and lock. */
        fun presence(serial: String, appeared: Boolean, note: OpWhy, at: Long): OpRecord =
            OpRecord(at, if (appeared) OpAction.APPEARED else OpAction.LEFT, OpSource.SYSTEM, OpOutcome.NOTED, serial, note)

        /** Unlock and lock only; null for every other command. */
        fun from(result: CommandResult, source: OpSource, serial: String?, at: Long): OpRecord? {
            val action = when (result.command) {
                CarCommand.UNLOCK -> OpAction.UNLOCK
                CarCommand.LOCK -> OpAction.LOCK
                else -> return null
            }
            val outcome = when (result) {
                is CommandResult.Done -> OpOutcome.DONE
                is CommandResult.Unconfirmed -> OpOutcome.UNCONFIRMED
                is CommandResult.Failed -> OpOutcome.FAILED
            }
            val why = (result as? CommandResult.Failed)?.let { classify(it.reason) }
            return OpRecord(at, action, source, outcome, serial.orEmpty(), why)
        }

        fun classify(reason: String): OpWhy = when {
            reason == "Another command is still running" -> OpWhy.BUSY
            reason == "Not connected" -> OpWhy.NOT_CONNECTED
            reason.equals("Disconnected", ignoreCase = true) -> OpWhy.DISCONNECTED
            else -> OpWhy.REFUSED
        }

        private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? =
            enumValues<T>().firstOrNull { it.name == name }
    }
}
