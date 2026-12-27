package com.simoneluconi.btcarkey.history

import com.simoneluconi.btcarkey.link.CommandResult
import com.simoneluconi.btcarkey.protocol.CarCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OperationHistoryTest {

    @Test
    fun `a record round-trips, and a broken line is dropped`() {
        val record = OpRecord(1_700_000_000_000, OpAction.LOCK, OpSource.COMFORT, OpOutcome.FAILED, "AA:BB:CC:DD:EE:FF", OpWhy.LINK_LOST)
        assertEquals(record, OperationHistory.decode(OperationHistory.encode(record)))
        val plain = OpRecord(12, OpAction.UNLOCK, OpSource.MANUAL, OpOutcome.DONE, "", null)
        assertEquals(plain, OperationHistory.decode(OperationHistory.encode(plain)))
        assertNull(OperationHistory.decode("not a record"))
        assertNull(OperationHistory.decode("1|UNLOCK|MANUAL|DONE|serial|NO_SUCH"))
    }

    @Test
    fun `newest stays first and the list stops at the cap`() {
        val first = OpRecord(1, OpAction.UNLOCK, OpSource.MANUAL, OpOutcome.DONE, "s")
        var list = OperationHistory.accept(emptyList(), first)
        repeat(OperationHistory.MAX_COMMANDS) { i ->
            list = OperationHistory.accept(list, first.copy(at = i + 2L))
        }
        assertEquals(OperationHistory.MAX_COMMANDS, list.size)
        assertEquals(OperationHistory.MAX_COMMANDS + 1L, list.first().at)
        assertEquals(2L, list.last().at)
    }

    @Test
    fun `range reports never push out unlock and lock`() {
        val unlock = OpRecord(1, OpAction.UNLOCK, OpSource.MANUAL, OpOutcome.DONE, "s")
        var list = OperationHistory.accept(emptyList(), unlock)
        repeat(OperationHistory.MAX_REPORTS * 2) { i ->
            list = OperationHistory.accept(list, OperationHistory.presence("s", appeared = i % 2 == 0, OpWhy.STARTED, i + 2L))
        }
        assertEquals(OperationHistory.MAX_REPORTS + 1, list.size)
        assertEquals(unlock, list.last())
    }

    @Test
    fun `failure reasons map onto a short result`() {
        assertEquals(OpWhy.BUSY, OperationHistory.classify("Another command is still running"))
        assertEquals(OpWhy.NOT_CONNECTED, OperationHistory.classify("Not connected"))
        assertEquals(OpWhy.DISCONNECTED, OperationHistory.classify("Disconnected"))
        assertEquals(OpWhy.REFUSED, OperationHistory.classify("error 7"))
    }

    @Test
    fun `only unlock and lock are kept`() {
        assertNull(OperationHistory.from(CommandResult.Done(CarCommand.TRUNK), OpSource.MANUAL, "s", 1))
        val failed = OperationHistory.from(CommandResult.Failed(CarCommand.UNLOCK, "Not connected"), OpSource.MANUAL, "s", 2)!!
        assertEquals(OpAction.UNLOCK, failed.action)
        assertEquals(OpOutcome.FAILED, failed.outcome)
        assertEquals(OpWhy.NOT_CONNECTED, failed.why)
        val comfort = OperationHistory.from(CommandResult.Unconfirmed(CarCommand.LOCK), OpSource.COMFORT, null, 3)!!
        assertEquals(OpAction.LOCK, comfort.action)
        assertEquals(OpSource.COMFORT, comfort.source)
        assertEquals("", comfort.serial)
        assertEquals(OpOutcome.UNCONFIRMED, comfort.outcome)
    }

    @Test
    fun `a system range report sits in the same list and round-trips`() {
        val appeared = OperationHistory.presence("AA:BB:CC:DD:EE:FF", appeared = true, OpWhy.STARTED, 20)
        val left = OperationHistory.presence("AA:BB:CC:DD:EE:FF", appeared = false, OpWhy.ENDED, 21)
        assertEquals(appeared, OperationHistory.decode(OperationHistory.encode(appeared)))
        assertEquals(left, OperationHistory.decode(OperationHistory.encode(left)))
        assertEquals(OpAction.APPEARED, appeared.action)
        assertEquals(OpAction.LEFT, left.action)
        assertEquals(OpSource.SYSTEM, appeared.source)
        assertEquals(OpOutcome.NOTED, left.outcome)
        val list = OperationHistory.accept(listOf(appeared), left)
        assertEquals(left, list.first())
        assertEquals(appeared, list.last())
    }
}
