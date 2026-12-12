package com.gesaracino.cithara.library.album

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import java.util.Date

/**
 * The Gson used for JSON stored in the library cache.
 *
 * It is separate from the Retrofit Gson so that the on-disk format cannot change by accident.
 * [Date] is written as epoch milliseconds (a JSON number) and read back from one, and `null`
 * stays `null`. Gson's default `Date` format depends on the default locale and time zone, so it
 * must never be used for persisted data.
 */
object LibraryJson {
    private val dateAdapter = object : TypeAdapter<Date>() {
        override fun write(out: JsonWriter, value: Date?) {
            if (value == null) out.nullValue() else out.value(value.time)
        }

        override fun read(reader: JsonReader): Date? = Date(reader.nextLong())
    }.nullSafe()

    val gson: Gson = GsonBuilder()
        .registerTypeAdapter(Date::class.java, dateAdapter)
        .create()
}
