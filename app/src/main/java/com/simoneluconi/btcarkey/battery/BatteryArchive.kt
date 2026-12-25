package com.simoneluconi.btcarkey.battery

import com.simoneluconi.btcarkey.EventLog
import java.io.File
import java.io.IOException

/**
 * Every battery reading ever recorded, one line each ([BatteryHistory.encode]), only ever appended:
 * the long-term data to calibrate voltage against %. Separate from the event log and from the
 * capped [BatteryHistory] list, and kept when a box is removed. A reading is some 40 bytes.
 */
class BatteryArchive(private val file: File) {
    /** Starts the file with [samples]; does nothing when it already exists. */
    @Synchronized
    fun seed(samples: List<BatterySample>) {
        if (file.exists() || samples.isEmpty()) return
        write {
            // Through a temporary file, so an interrupted copy is done again next time
            val partial = File(file.path + ".tmp")
            partial.writeText(samples.joinToString("") { BatteryHistory.encode(it) + "\n" })
            if (!partial.renameTo(file)) throw IOException("rename failed")
        }
    }

    @Synchronized
    fun append(sample: BatterySample) = write { file.appendText(BatteryHistory.encode(sample) + "\n") }

    /** A full disk must not break the connection. */
    private fun write(block: () -> Unit) {
        try {
            file.parentFile?.mkdirs()
            block()
        } catch (e: IOException) {
            EventLog.log("Battery: couldn't archive the reading (${e.javaClass.simpleName})")
        }
    }
}
