package com.gesaracino.cithara.testutil

import java.io.DataInputStream

/**
 * Reads the class-retention annotations of a field straight from the `.class` bytes.
 *
 * `androidx.annotation.Keep` has `CLASS` retention: the compiler writes it into the class file
 * (`RuntimeInvisibleAnnotations`) but reflection cannot see it, so a guard test has to read the
 * file. Only what the tests need is parsed: the constant pool, fields and their annotations.
 */
object ClassFileAnnotations {

    /** Descriptors (for example `Landroidx/annotation/Keep;`) of the annotations on [fieldName]. */
    fun fieldAnnotations(owner: Class<*>, fieldName: String): Set<String> {
        val path = owner.name.replace('.', '/') + ".class"
        val stream = checkNotNull(owner.classLoader?.getResourceAsStream(path)) { "no class file for $path" }
        return stream.use { DataInputStream(it.buffered()).parseField(fieldName) }
    }

    private fun DataInputStream.parseField(fieldName: String): Set<String> {
        check(readInt() == 0xCAFEBABE.toInt()) { "not a class file" }
        skipBytes(4) // minor, major
        val cp = readConstantPool()
        skipBytes(6) // access, this, super
        repeat(readUnsignedShort()) { skipBytes(2) } // interfaces
        var found: Set<String>? = null
        repeat(readUnsignedShort()) {
            skipBytes(2) // access
            val name = cp[readUnsignedShort()] as String
            skipBytes(2) // descriptor
            val annotations = mutableSetOf<String>()
            repeat(readUnsignedShort()) {
                val attribute = cp[readUnsignedShort()] as String
                val length = readInt()
                if (attribute == "RuntimeInvisibleAnnotations" || attribute == "RuntimeVisibleAnnotations") {
                    repeat(readUnsignedShort()) { annotations.add(readAnnotation(cp)) }
                } else {
                    skipBytes(length)
                }
            }
            if (name == fieldName) found = annotations
        }
        return checkNotNull(found) { "no field named $fieldName" }
    }

    /** Constant pool as index to value; only UTF-8 entries carry a value, the rest are placeholders. */
    private fun DataInputStream.readConstantPool(): Array<Any?> {
        val pool = arrayOfNulls<Any>(readUnsignedShort())
        var i = 1
        while (i < pool.size) {
            when (val tag = readUnsignedByte()) {
                1 -> pool[i] = readUTF()
                3, 4, 9, 10, 11, 12, 17, 18 -> skipBytes(4)
                5, 6 -> { skipBytes(8); i++ }
                7, 8, 16, 19, 20 -> skipBytes(2)
                15 -> skipBytes(3)
                else -> error("unknown constant pool tag $tag")
            }
            i++
        }
        return pool
    }

    private fun DataInputStream.readAnnotation(cp: Array<Any?>): String {
        val type = cp[readUnsignedShort()] as String
        repeat(readUnsignedShort()) {
            skipBytes(2) // element name
            skipElementValue()
        }
        return type
    }

    private fun DataInputStream.skipElementValue() {
        when (val tag = readUnsignedByte().toChar()) {
            'e' -> skipBytes(4)
            '@' -> { skipBytes(2); repeat(readUnsignedShort()) { skipBytes(2); skipElementValue() } }
            '[' -> repeat(readUnsignedShort()) { skipElementValue() }
            else -> { check(tag in "BCDFIJSZsc"); skipBytes(2) }
        }
    }
}
