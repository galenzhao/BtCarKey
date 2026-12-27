package com.simoneluconi.btcarkey

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.io.Writer
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Event log shown in the app and mirrored to logcat (tag "BtCarKey"). Also kept in a file in the
 * app's storage, so a session at the car can be read afterwards at the PC: logcat only holds a few
 * minutes. Pull it with `scripts\pull-log.cmd`.
 *
 * The file lives in the app's own files directory, so an update (install over the existing app)
 * keeps it. Only uninstalling the app deletes it. The on-screen list is filled from that file at
 * startup, otherwise an update looks like the log was lost. Each line starts with [BuildConfig.BUILD_LABEL]
 * so a file that spans several installs still shows which build wrote which line.
 */
object EventLog {
    private const val TAG = "BtCarKey"
    private const val MAX_LINES = 400
    /** Each file holds 10 MB, 200 MB in all: generous while smart unlock is being tuned in the field, to cut once it is settled. */
    private const val MAX_FILE_BYTES = 10L * 1024 * 1024
    private const val KEPT_FILES = 20
    /** Sharing sends the newest files only: the whole log is too big for a mail. The PC reads it all. */
    private const val SHARED_FILES = 2
    /** How much of the files' end is read for the screen at startup. */
    private const val RESTORE_BYTES = 512L * 1024
    /** Bumped when older log files must not survive (2: GATT lines without raw bytes). */
    private const val LOG_FORMAT = 2
    private const val FORMAT_KEY = "format"
    private val dateTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    /** Where the time starts in a [dateTimeFormat] stamp: the app's log shows the time only. */
    private const val TIME_START = 11
    /** Lines that come by the second: in the file only. */
    private val fileOnly = listOf("Smart: sample ", "Smart: heard ")

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    /** The latest lines, oldest first. */
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Volatile
    private var file: File? = null
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "event-log").apply { isDaemon = true } }
    private val queued = AtomicInteger()

    // The open file, on the writer thread only: one open per file, not one per line
    private var out: Writer? = null
    private var outBytes = 0L

    /** Starts the file copy: files/log/events.txt. */
    fun init(context: Context) {
        if (file != null) return
        val dir = File(context.filesDir, "log").apply { mkdirs() }
        // Logs written before LOG_FORMAT could hold raw GATT bytes (a device key at pairing): wiped once
        val prefs = context.getSharedPreferences("event_log", Context.MODE_PRIVATE)
        if (prefs.getInt(FORMAT_KEY, 0) < LOG_FORMAT) {
            dir.listFiles()?.forEach { it.delete() }
            prefs.edit().putInt(FORMAT_KEY, LOG_FORMAT).apply()
        }
        file = dir.resolve("events.txt")
        restoreScreen(dir)
    }

    /** Time and message, as the on-screen log shows them. Sample lines stay in the file only. */
    internal fun shownFromFile(fileLine: String): String? {
        if (fileLine.isBlank() || fileOnly.any(fileLine::contains)) return null
        return if (fileLine.length > TIME_START) fileLine.substring(TIME_START) else fileLine
    }

    /** Puts the recent file lines back on screen. */
    private fun restoreScreen(dir: File) {
        _lines.value = recentLines(storedFiles(dir), RESTORE_BYTES)
    }

    /**
     * The last [MAX_LINES] lines to show from [files] (oldest first), oldest first. Reads [budget]
     * bytes at most, from the end: the whole log would hold up the app's start.
     */
    internal fun recentLines(files: List<File>, budget: Long): List<String> {
        val chunks = ArrayDeque<String>()
        var left = budget
        for (stored in files.asReversed()) {
            if (left <= 0) break
            val size = stored.length()
            val take = minOf(size, left)
            val bytes = ByteArray(take.toInt())
            RandomAccessFile(stored, "r").use {
                it.seek(size - take)
                it.readFully(bytes)
            }
            val text = bytes.toString(Charsets.UTF_8)
            // Cut in the middle: the first line is only a piece
            chunks.addFirst(if (take < size) text.substringAfter('\n', "") else text)
            left -= take
        }
        return chunks.flatMap { it.lineSequence() }.mapNotNull(::shownFromFile).takeLast(MAX_LINES)
    }

    private fun storedFiles(dir: File): List<File> =
        ((KEPT_FILES - 1 downTo 1).map { dir.resolve("events.$it.txt") } + dir.resolve("events.txt")).filter { it.exists() }

    /** The newest log files, oldest first, for sharing. */
    fun files(): List<File> {
        val dir = file?.parentFile ?: return emptyList()
        return storedFiles(dir).takeLast(SHARED_FILES)
    }

    /**
     * [screen] false keeps a line in the file and logcat only. Per-sample signal readings use that:
     * a visit logs one a second, which would push the on-screen log out.
     */
    fun log(message: String, screen: Boolean = true) {
        val text = "${BuildConfig.BUILD_LABEL} $message"
        Log.i(TAG, text)
        val stamp = LocalDateTime.now().format(dateTimeFormat)
        val line = "${stamp.substring(TIME_START)} $text"
        if (screen) synchronized(_lines) {
            val next = _lines.value + line
            _lines.value = if (next.size > MAX_LINES) next.takeLast(MAX_LINES) else next
        }
        file?.let { target ->
            queued.incrementAndGet()
            writer.execute { append(target, "$stamp $text\n") }
        }
    }

    /** Waits, briefly, until everything logged so far is in the file. */
    internal fun flush() {
        runCatching { writer.submit { out?.flush() }.get(1, TimeUnit.SECONDS) }
    }

    fun clearScreen() {
        synchronized(_lines) { _lines.value = emptyList() }
    }

    private fun append(target: File, text: String) {
        try {
            if (outBytes > MAX_FILE_BYTES) {
                runCatching { out?.close() }
                out = null
                rotate(target)
            }
            val writer = out ?: FileOutputStream(target, true).bufferedWriter().also {
                out = it
                outBytes = target.length()
            }
            writer.write(text)
            outBytes += text.length
            // Flushed as soon as no other line waits: in the file within milliseconds, a burst costs one write
            if (queued.get() <= 1) writer.flush()
        } catch (_: Exception) {
            runCatching { out?.close() }
            out = null
        } finally {
            // Exactly one decrement per queued line, failure or not, so the count can't drift
            queued.decrementAndGet()
        }
    }

    /** events.txt -> events.1.txt -> ... ; the oldest goes. */
    private fun rotate(target: File) {
        val dir = target.parentFile ?: return
        dir.resolve("events.${KEPT_FILES - 1}.txt").delete()
        for (i in KEPT_FILES - 2 downTo 1) dir.resolve("events.$i.txt").renameTo(dir.resolve("events.${i + 1}.txt"))
        target.renameTo(dir.resolve("events.1.txt"))
    }
}
