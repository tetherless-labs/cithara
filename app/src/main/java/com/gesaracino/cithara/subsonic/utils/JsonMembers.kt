package com.gesaracino.cithara.subsonic.utils

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.subsonic.models.Starred2
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.TypeAdapter
import com.google.gson.TypeAdapterFactory
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter

/** The members the JSON of one object held: all of them, and those sent as `null`. */
class JsonMembers(private val present: Set<String>, private val nulls: Set<String>) {
    fun wasSent(member: String): Boolean = member in present
    fun wasSentAsNull(member: String): Boolean = member in nulls
}

/**
 * A model that remembers what its JSON held. The parser reads an explicit `null` like a member left
 * out (SUB-RESP-002), and a missing number like 0; code that replaces saved data with an answer has
 * to know the difference. [jsonMembers] is null for an object the app's client did not read (built
 * in code, or by a plain Gson): then nothing is concluded from it.
 */
interface JsonMembersAware {
    var jsonMembers: JsonMembers?

    /** True only if the JSON held [member] with the value `null`. */
    fun sentAsNull(member: String): Boolean = jsonMembers?.wasSentAsNull(member) == true
}

/**
 * Fills [JsonMembersAware.jsonMembers]; the values are those of the plain parser.
 *
 * The record is taken from a [JsonElement] tree of the object, which costs several times the memory
 * of the parsed objects while it lives. That is accepted where the object is small: album lists come
 * in pages of 500 at most, and the entries of the other lists and the single objects are small.
 * [Starred2] and [PlaylistWithSongs] are answers without pages that hold every starred song and every
 * song of a playlist, so their lists are read member by member instead ([Starred2Adapter],
 * [PlaylistAdapter]).
 */
class JsonMembersAdapterFactory : TypeAdapterFactory {
    override fun <T : Any?> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T>? {
        if (!JsonMembersAware::class.java.isAssignableFrom(type.rawType)) return null
        val delegate = gson.getDelegateAdapter(this, type)
        @Suppress("UNCHECKED_CAST")
        if (type.rawType == Starred2::class.java) {
            return Starred2Adapter(gson, delegate as TypeAdapter<Starred2?>) as TypeAdapter<T>
        }
        val elements = gson.getAdapter(JsonElement::class.java)
        if (type.rawType == PlaylistWithSongs::class.java) {
            return PlaylistAdapter(gson, delegate as TypeAdapter<PlaylistWithSongs?>, elements) as TypeAdapter<T>
        }
        return object : TypeAdapter<T>() {
            override fun write(out: JsonWriter, value: T) = delegate.write(out, value)

            override fun read(reader: JsonReader): T {
                val element = elements.read(reader)
                val value = delegate.fromJsonTree(element)
                if (value is JsonMembersAware && element.isJsonObject) {
                    val members = element.asJsonObject.entrySet()
                    value.jsonMembers = JsonMembers(
                        members.mapTo(HashSet()) { it.key },
                        members.filter { it.value.isJsonNull }.mapTo(HashSet()) { it.key },
                    )
                }
                return value
            }
        }
    }
}

/** Reads a [Starred2] without a tree. Anything but an object is left to [delegate]. */
private class Starred2Adapter(gson: Gson, private val delegate: TypeAdapter<Starred2?>) : TypeAdapter<Starred2?>() {
    private val artists = gson.listAdapter<ArtistID3>(ArtistID3::class.java)
    private val albums = gson.listAdapter<AlbumID3>(AlbumID3::class.java)
    private val songs = gson.listAdapter<Child>(Child::class.java)

    override fun write(out: JsonWriter, value: Starred2?) = delegate.write(out, value)

    override fun read(reader: JsonReader): Starred2? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) return delegate.read(reader)
        val value = Starred2()
        val present = HashSet<String>()
        val nulls = HashSet<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            present += name
            // A member sent twice counts as it was sent last.
            if (reader.peek() == JsonToken.NULL) nulls += name else nulls -= name
            when (name) {
                "artist" -> value.artists = artists.read(reader)
                "album" -> value.albums = albums.read(reader)
                "song" -> value.songs = songs.read(reader)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        value.jsonMembers = JsonMembers(present, nulls)
        return value
    }
}

/**
 * Reads a [PlaylistWithSongs] with a tree of its own members only, not of its songs. Anything but an
 * object is left to [delegate].
 */
private class PlaylistAdapter(
    gson: Gson,
    private val delegate: TypeAdapter<PlaylistWithSongs?>,
    private val elements: TypeAdapter<JsonElement>,
) : TypeAdapter<PlaylistWithSongs?>() {
    private val songs = gson.listAdapter<Child>(Child::class.java)

    override fun write(out: JsonWriter, value: PlaylistWithSongs?) = delegate.write(out, value)

    override fun read(reader: JsonReader): PlaylistWithSongs? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) return delegate.read(reader)
        val rest = JsonObject()
        var entries: List<Child>? = null
        val present = HashSet<String>()
        val nulls = HashSet<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            present += name
            // A member sent twice counts as it was sent last.
            if (reader.peek() == JsonToken.NULL) nulls += name else nulls -= name
            if (name == "entry") entries = songs.read(reader) else rest.add(name, elements.read(reader))
        }
        reader.endObject()
        val value = delegate.fromJsonTree(rest) ?: return null
        value.entries = entries
        value.jsonMembers = JsonMembers(present, nulls)
        return value
    }
}

@Suppress("UNCHECKED_CAST")
private fun <E> Gson.listAdapter(item: Class<E>): TypeAdapter<List<E>?> =
    getAdapter(TypeToken.getParameterized(List::class.java, item)) as TypeAdapter<List<E>?>
