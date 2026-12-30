package com.gesaracino.cithara.testutil

import com.gesaracino.cithara.App
import okhttp3.OkHttpClient
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * Everything the app writes to the device log while it is started: `android.util.Log` (and Media3's log through it),
 * the HTTP logging of the client (`java.util.logging` on the JVM), printed stack traces, and what a test adds as a
 * caller's log call. The server log is switched on, so its device lines are among them. Lines are kept in memory and
 * never put into a message: [find] names only where something was found.
 */
class CapturedLog {
    private val added = mutableListOf<Pair<String, String>>()
    private val printed = ByteArrayOutputStream()
    private var errorBefore: PrintStream? = null

    // Held by a field: java.util.logging keeps loggers weakly.
    private val httpLog = Logger.getLogger(OkHttpClient::class.java.name)
    private var levelBefore: Level? = null
    private var parentBefore = true
    private val handler = object : Handler() {
        override fun publish(record: LogRecord) =
            add("HTTP logging", record.message.orEmpty() + record.thrown?.stackTraceToString().orEmpty())

        override fun flush() = Unit

        override fun close() = Unit
    }

    fun start() {
        App.getInstance().preferences.edit().putBoolean("server_log_enabled", true).commit()
        levelBefore = httpLog.level
        parentBefore = httpLog.useParentHandlers
        httpLog.level = Level.ALL
        httpLog.useParentHandlers = false
        httpLog.addHandler(handler)
        errorBefore = System.err
        System.setErr(PrintStream(printed, true))
        ShadowLog.clear()
    }

    fun stop() {
        errorBefore?.let { System.setErr(it) }
        httpLog.removeHandler(handler)
        httpLog.useParentHandlers = parentBefore
        httpLog.level = levelBefore
    }

    /** What a log call that is given [failure] writes: every message of its cause chain. */
    fun add(source: String, failure: Throwable) = add(source, failure.stackTraceToString())

    private fun add(source: String, line: String) {
        synchronized(added) { added += source to line }
    }

    /** Every line with the tag or place that wrote it. */
    private fun lines(): List<Pair<String, String>> =
        ShadowLog.getLogs().map { it.tag to it.msg.orEmpty() + it.throwable?.stackTraceToString().orEmpty() } +
            synchronized(added) { added.toList() } +
            printed.toString().lines().map { "stderr" to it }

    fun hasLine(source: String, text: String): Boolean = lines().any { it.first == source && text in it.second }

    /** "kind (source)" for every kind of [marks] that a line holds; empty when none does. Never the line itself. */
    fun find(marks: List<Pair<String, Regex>>): List<String> = lines().flatMap { (source, line) ->
        marks.filter { it.second.containsMatchIn(line) }.map { "${it.first} ($source)" }
    }.distinct()

    companion object {
        /** A stream, cover or download address, with its server. */
        val MEDIA_ADDRESS = "a media address" to Regex("""https?://[^\s]*/rest/(stream|download|getCoverArt)""")

        fun value(kind: String, value: String): Pair<String, Regex> {
            require(value.length >= 6) { "too short to be looked for" }
            return kind to Regex(Regex.escape(value))
        }
    }
}
