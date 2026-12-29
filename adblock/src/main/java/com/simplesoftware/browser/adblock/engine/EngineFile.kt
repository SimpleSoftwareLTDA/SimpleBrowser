package com.simplesoftware.browser.adblock.engine

import com.simplesoftware.browser.adblock.AdblockFormatException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32

/**
 * The file of a compiled engine: a header, then sections of primitive arrays, little-endian.
 *
 * Header (32 bytes): magic `TVBA`, format version (int), fingerprint of the lists (long), creation time
 * (long), length of the body (int), CRC32 of the body (int).
 * A section: id, kind (1 bytes, 2 ints, 3 longs, 4 shorts), number of elements, a zero int, then the elements,
 * padded to 8 bytes. Every section body is 8-byte aligned so [read] can slice [ByteBuffer], [ShortBuffer],
 * [IntBuffer], and [LongBuffer] views directly over a read-only [java.nio.MappedByteBuffer].
 */
internal object EngineFile {
    /** Raise it whenever what is written changes: older files are compiled again from the lists */
    const val FORMAT_VERSION = 3
    private const val MAGIC = 0x41425654 // "TVBA" in little-endian bytes
    private const val HEADER_SIZE = 32
    private const val KIND_BYTES = 1
    private const val KIND_INTS = 2
    private const val KIND_LONGS = 3
    private const val KIND_SHORTS = 4

    const val FLAGS = 1
    const val PATTERN_META = 2
    const val LONG_PATTERN_IDS = 3
    const val DOMAIN_REF_IDS = 4
    const val POOL = 5
    const val DOMAIN_LISTS = 6
    const val DOMAIN_HASHES = 7
    const val REGEX_IDS = 8
    const val REGEX_LITERALS = 9
    /** Small numbers: the count of page blocking filters */
    const val INFO = 10
    const val LONG_PATTERN_OFFSETS = 11
    const val LONG_PATTERN_LENGTHS = 12
    const val DOMAIN_REF_VALUES = 13
    /** The buffers of an [IndexTable] ([IndexTable.buffers]) */
    const val TABLE_ARRAYS = 7

    /** The buffers of the [CosmeticIndex] ([CosmeticIndex.buffers]) */
    fun cosmeticSection(array: Int) = 200 + array

    fun tableSection(table: Int, array: Int) = 100 + table * 10 + array

    private const val STREAM_BUFFER_SIZE = 256 * 1024
    private const val WRITE_BUFFER_SIZE = 64 * 1024
    /**
     * Zero-copy `CRC32.update(ByteBuffer)` was added in API 26 (present on JDK 21); looked up reflectively so
     * `:adblock` stays free of `android.*` imports while falling back cleanly on API 24-25.
     */
    private val crcUpdateByteBuffer: Method? = try {
        CRC32::class.java.getMethod("update", ByteBuffer::class.java)
    } catch (_: Throwable) {
        null
    }

    class Header(
        val fingerprint: Long,
        val createdAt: Long,
        val bodyLength: Int,
        val expectedCrc: Int,
    )

    class Content(val fingerprint: Long, val createdAt: Long, val sections: Map<Int, Any>)

    fun write(file: File, fingerprint: Long, createdAt: Long, sections: Map<Int, Any>) {
        var bodySize = 0L
        val sortedIds = IntArray(sections.size)
        var idx = 0
        for ((id, section) in sections) {
            sortedIds[idx++] = id
            bodySize += 16 + padded(byteSize(section))
        }
        require(bodySize < Int.MAX_VALUE) { "engine too large" }
        sortedIds.sort()

        // A process killed while writing leaves the previous file as it was
        val dir = file.absoluteFile.parentFile
        dir?.mkdirs()
        val temp = File(dir, file.name + ".tmp")
        val scratchBytes = ByteArray(WRITE_BUFFER_SIZE)
        val scratch = ByteBuffer.wrap(scratchBytes).order(ByteOrder.LITTLE_ENDIAN)
        val crc = CRC32()
        try {
            RandomAccessFile(temp, "rw").use { raf ->
                val channel = raf.channel
                raf.setLength(0L)
                channel.position(HEADER_SIZE.toLong())
                for (id in sortedIds) {
                    val section = sections.getValue(id)
                    val dataBytes = writeSection(channel, crc, scratch, scratchBytes, id, section)
                    val padding = ((8 - (dataBytes % 8)) % 8).toInt()
                    if (padding > 0) {
                        for (i in 0 until padding) scratchBytes[i] = 0
                        crc.update(scratchBytes, 0, padding)
                        scratch.position(0).limit(padding)
                        writeFully(channel, scratch)
                    }
                }
                scratch.position(0).limit(HEADER_SIZE)
                scratch.putInt(0, MAGIC)
                    .putInt(4, FORMAT_VERSION)
                    .putLong(8, fingerprint)
                    .putLong(16, createdAt)
                    .putInt(24, bodySize.toInt())
                    .putInt(28, crc.value.toInt())
                channel.position(0L)
                writeFully(channel, scratch)
                raf.fd.sync()
            }
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
        if (!temp.renameTo(file)) {
            //renameTo does not replace on some platforms (Windows); Android's rename does
            file.delete()
            if (!temp.renameTo(file)) throw IOException("can not rename $temp to $file")
        }
    }

    private fun writeSection(
        channel: FileChannel,
        crc: CRC32,
        scratch: ByteBuffer,
        scratchBytes: ByteArray,
        id: Int,
        section: Any,
    ): Long {
        val kind: Int
        val count: Int
        val dataBytes: Long
        when (section) {
            is ByteBuffer -> {
                kind = KIND_BYTES
                count = section.capacity()
                dataBytes = count.toLong()
            }
            is ShortBuffer -> {
                kind = KIND_SHORTS
                count = section.capacity()
                dataBytes = count * 2L
            }
            is IntBuffer -> {
                kind = KIND_INTS
                count = section.capacity()
                dataBytes = count * 4L
            }
            is LongBuffer -> {
                kind = KIND_LONGS
                count = section.capacity()
                dataBytes = count * 8L
            }
            else -> throw IllegalArgumentException("section $id: ${section.javaClass}")
        }
        scratch.position(0).limit(16)
        scratch.putInt(0, id).putInt(4, kind).putInt(8, count).putInt(12, 0)
        crc.update(scratchBytes, 0, 16)
        writeFully(channel, scratch)

        if (count == 0) return 0L
        when (section) {
            is ByteBuffer -> {
                val dup = section.duplicate()
                dup.clear()
                if (dup.hasArray()) {
                    crc.update(dup.array(), dup.arrayOffset(), count)
                    writeFully(channel, dup)
                } else {
                    while (dup.hasRemaining()) {
                        val chunk = minOf(scratchBytes.size, dup.remaining())
                        dup.get(scratchBytes, 0, chunk)
                        crc.update(scratchBytes, 0, chunk)
                        scratch.position(0).limit(chunk)
                        writeFully(channel, scratch)
                    }
                }
            }
            is ShortBuffer -> {
                val dup = section.duplicate()
                dup.clear()
                val view = scratch.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                view.clear()
                val shortView = view.asShortBuffer()
                while (dup.hasRemaining()) {
                    val elems = minOf(shortView.capacity(), dup.remaining())
                    val prevLimit = dup.limit()
                    dup.limit(dup.position() + elems)
                    shortView.clear()
                    shortView.put(dup)
                    dup.limit(prevLimit)
                    val bytes = elems * 2
                    crc.update(scratchBytes, 0, bytes)
                    scratch.position(0).limit(bytes)
                    writeFully(channel, scratch)
                }
            }
            is IntBuffer -> {
                val dup = section.duplicate()
                dup.clear()
                val view = scratch.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                view.clear()
                val intView = view.asIntBuffer()
                while (dup.hasRemaining()) {
                    val elems = minOf(intView.capacity(), dup.remaining())
                    val prevLimit = dup.limit()
                    dup.limit(dup.position() + elems)
                    intView.clear()
                    intView.put(dup)
                    dup.limit(prevLimit)
                    val bytes = elems * 4
                    crc.update(scratchBytes, 0, bytes)
                    scratch.position(0).limit(bytes)
                    writeFully(channel, scratch)
                }
            }
            is LongBuffer -> {
                val dup = section.duplicate()
                dup.clear()
                val view = scratch.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                view.clear()
                val longView = view.asLongBuffer()
                while (dup.hasRemaining()) {
                    val elems = minOf(longView.capacity(), dup.remaining())
                    val prevLimit = dup.limit()
                    dup.limit(dup.position() + elems)
                    longView.clear()
                    longView.put(dup)
                    dup.limit(prevLimit)
                    val bytes = elems * 8
                    crc.update(scratchBytes, 0, bytes)
                    scratch.position(0).limit(bytes)
                    writeFully(channel, scratch)
                }
            }
        }
        return dataBytes
    }

    private fun writeFully(channel: FileChannel, buffer: ByteBuffer) {
        while (buffer.hasRemaining()) channel.write(buffer)
    }

    fun readHeader(file: File): Header {
        val headerBytes = ByteArray(HEADER_SIZE)
        FileInputStream(file).use { input ->
            readFully(input, headerBytes, 0, HEADER_SIZE, "truncated header")
        }
        return parseHeader(ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN))
    }

    private fun parseHeader(buffer: ByteBuffer): Header {
        if (buffer.capacity() < HEADER_SIZE) throw AdblockFormatException("truncated header")
        if (buffer.getInt(0) != MAGIC) throw AdblockFormatException("not an engine file")
        val version = buffer.getInt(4)
        if (version != FORMAT_VERSION) throw AdblockFormatException("format version $version, not $FORMAT_VERSION")
        val fingerprint = buffer.getLong(8)
        val createdAt = buffer.getLong(16)
        val bodyLength = buffer.getInt(24)
        val expectedCrc = buffer.getInt(28)
        if (bodyLength < 0) throw AdblockFormatException("truncated or extended body")
        return Header(fingerprint, createdAt, bodyLength, expectedCrc)
    }

    /**
     * Maps the engine file read-only with [FileChannel.MapMode.READ_ONLY], validates the header and
     * streaming CRC32 without copying sections onto the Java heap, and returns little-endian buffer slices
     * backed by the mapping. The channel is closed right after mapping (safe on Linux and Android).
     */
    fun read(file: File): Content {
        val mapped = FileInputStream(file).use { input ->
            val channel = input.channel
            val fileLength = channel.size()
            if (fileLength < HEADER_SIZE) throw AdblockFormatException("truncated header")
            if (fileLength > Int.MAX_VALUE) throw AdblockFormatException("engine too large")
            channel.map(FileChannel.MapMode.READ_ONLY, 0, fileLength)
        }
        mapped.order(ByteOrder.LITTLE_ENDIAN)
        return read(mapped)
    }

    fun read(bytes: ByteArray): Content = read(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))

    private fun read(buffer: ByteBuffer): Content {
        val header = parseHeader(buffer)
        if (header.bodyLength.toLong() != (buffer.limit() - HEADER_SIZE).toLong()) {
            throw AdblockFormatException("truncated or extended body")
        }
        val crc = CRC32()
        if (buffer.hasArray()) {
            crc.update(buffer.array(), buffer.arrayOffset() + HEADER_SIZE, header.bodyLength)
        } else if (header.bodyLength > 0) {
            val dup = buffer.duplicate()
            dup.position(HEADER_SIZE)
            dup.limit(HEADER_SIZE + header.bodyLength)
            if (crcUpdateByteBuffer != null) {
                crcUpdateByteBuffer.invoke(crc, dup)
            } else {
                // CRC32.update(ByteBuffer) requires API 26; stream through a fixed scratch buffer for minSdk 24
                val scratch = ByteArray(minOf(STREAM_BUFFER_SIZE, header.bodyLength))
                while (dup.hasRemaining()) {
                    val chunk = minOf(scratch.size, dup.remaining())
                    dup.get(scratch, 0, chunk)
                    crc.update(scratch, 0, chunk)
                }
            }
        }
        if (crc.value.toInt() != header.expectedCrc) throw AdblockFormatException("damaged body (CRC)")

        val sections = HashMap<Int, Any>()
        var position = HEADER_SIZE
        val end = HEADER_SIZE + header.bodyLength
        while (position < end) {
            if (end - position < 16) throw AdblockFormatException("truncated section header")
            val id = buffer.getInt(position)
            val kind = buffer.getInt(position + 4)
            val count = buffer.getInt(position + 8)
            position += 16
            val elementSize = when (kind) {
                KIND_BYTES -> 1
                KIND_SHORTS -> 2
                KIND_INTS -> 4
                KIND_LONGS -> 8
                else -> throw AdblockFormatException("section $id of kind $kind")
            }
            val dataBytes = count.toLong() * elementSize
            if (count < 0 || dataBytes > end - position) throw AdblockFormatException("section $id size")
            val view = slice(buffer, position, dataBytes.toInt())
            sections[id] = when (kind) {
                KIND_BYTES -> view
                KIND_SHORTS -> view.asShortBuffer()
                KIND_INTS -> view.asIntBuffer()
                else -> view.asLongBuffer()
            }
            position += dataBytes.toInt()
            val padding = (8 - position % 8) % 8
            if (padding > end - position) throw AdblockFormatException("section $id padding")
            position += padding
        }
        return Content(header.fingerprint, header.createdAt, sections)
    }

    private fun slice(buffer: ByteBuffer, start: Int, length: Int): ByteBuffer {
        val dup = buffer.duplicate()
        dup.position(start)
        dup.limit(start + length)
        return dup.slice().order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun readFully(
        input: FileInputStream,
        dest: ByteArray,
        offset: Int,
        length: Int,
        eofMessage: String,
    ) {
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val read = input.read(dest, pos, end - pos)
            if (read < 0) throw AdblockFormatException(eofMessage)
            pos += read
        }
    }

    fun byteSize(section: Any): Long = when (section) {
        is ByteBuffer -> section.capacity().toLong()
        is ShortBuffer -> section.capacity() * 2L
        is IntBuffer -> section.capacity() * 4L
        is LongBuffer -> section.capacity() * 8L
        else -> throw IllegalArgumentException(section.javaClass.toString())
    }

    fun isDirectBuffer(section: Any): Boolean = when (section) {
        is ByteBuffer -> section.isDirect
        is ShortBuffer -> section.isDirect
        is IntBuffer -> section.isDirect
        is LongBuffer -> section.isDirect
        else -> false
    }

    private fun padded(size: Long) = (size + 7) / 8 * 8
}
