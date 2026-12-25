package com.simoneluconi.btcarkey.battery

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BatteryArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private fun s(at: Long) = BatterySample(at, "AA:BB:CC:DD:EE:FF", 90, 3830)

    @Test
    fun `starts from the old readings once and keeps everything past the list's cap`() {
        val file = File(folder.root, "battery/readings.txt")
        BatteryArchive(file).seed(listOf(s(1), s(2)))
        val count = BatteryHistory.MAX + 10L
        val archive = BatteryArchive(file)
        for (i in 3..count) archive.append(s(i))
        archive.seed(listOf(s(99)))
        assertEquals((1..count).map(::s), file.readLines().map(BatteryHistory::decode))
    }
}
