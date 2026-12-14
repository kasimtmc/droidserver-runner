package com.plyg.droidserver.runner.container

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Katman arşivleri için en küçük tar okuyucu: ustar, PAX (`path`, `linkpath`, `size`) ve GNU uzun adlar. */
class TarReader(private val input: InputStream) {
    class Entry(val name: String, val type: Char, val mode: Int, val size: Long, val linkName: String)

    private var remaining = 0L
    private var padding = 0L

    /** Sıradaki girdi; arşiv bittiyse null. Önceki girdinin okunmayan içeriği atlanır. */
    fun next(): Entry? {
        skipFully(remaining + padding)
        remaining = 0
        padding = 0
        var paxPath: String? = null
        var paxLink: String? = null
        var paxSize: Long? = null
        var longName: String? = null
        var longLink: String? = null
        while (true) {
            val h = ByteArray(512)
            if (!readBlock(h)) return null
            if (h.all { it.toInt() == 0 }) return null
            val type = (h[156].toInt() and 0xff).toChar().let { if (it == '\u0000') '0' else it }
            val size = number(h, 124, 12)
            when (type) {
                'x' -> {
                    val pax = parsePax(String(readData(size), Charsets.UTF_8))
                    pax["path"]?.let { paxPath = it }
                    pax["linkpath"]?.let { paxLink = it }
                    pax["size"]?.toLongOrNull()?.let { paxSize = it }
                }
                'g' -> readData(size)
                'L' -> longName = String(readData(size), Charsets.UTF_8).trimEnd('\u0000')
                'K' -> longLink = String(readData(size), Charsets.UTF_8).trimEnd('\u0000')
                else -> {
                    val prefix = string(h, 345, 155)
                    val base = string(h, 0, 100)
                    val ustar = string(h, 257, 6).startsWith("ustar")
                    val name = paxPath ?: longName ?: if (ustar && prefix.isNotEmpty()) "$prefix/$base" else base
                    val link = paxLink ?: longLink ?: string(h, 157, 100)
                    val length = paxSize ?: size
                    val dataLength = if (type == '0' || type == '7') length else 0L
                    remaining = dataLength
                    padding = (512 - dataLength % 512) % 512
                    return Entry(name, type, number(h, 100, 8).toInt(), dataLength, link)
                }
            }
        }
    }

    /** Geçerli girdinin içeriği (yalnızca bir kez okunmalı). */
    fun content(): InputStream = object : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = input.read()
            if (b < 0) throw EOFException("arşiv yarıda kesildi")
            remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("arşiv yarıda kesildi")
            remaining -= n
            return n
        }
    }

    private fun readData(size: Long): ByteArray {
        if (size > 1_048_576) throw IOException("tar başlığı çok büyük")
        val data = ByteArray(size.toInt())
        readFully(data)
        skipFully((512 - size % 512) % 512)
        return data
    }

    private fun readBlock(b: ByteArray): Boolean {
        var off = 0
        while (off < b.size) {
            val n = input.read(b, off, b.size - off)
            if (n < 0) {
                if (off == 0) return false
                throw EOFException("arşiv yarıda kesildi")
            }
            off += n
        }
        return true
    }

    private fun readFully(b: ByteArray) {
        if (!readBlock(b) && b.isNotEmpty()) throw EOFException("arşiv yarıda kesildi")
    }

    private fun skipFully(n: Long) {
        var left = n
        val buf = ByteArray(8192)
        while (left > 0) {
            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (r < 0) throw EOFException("arşiv yarıda kesildi")
            left -= r
        }
    }

    private fun string(h: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && h[end].toInt() != 0) end++
        return String(h, off, end - off, Charsets.UTF_8)
    }

    /** Sekizlik sayı; ilk baytın üst biti 1 ise ikilik (base-256) biçim. */
    private fun number(h: ByteArray, off: Int, len: Int): Long {
        if (h[off].toInt() and 0x80 != 0) {
            var v = 0L
            for (i in off + 1 until off + len) v = (v shl 8) or (h[i].toLong() and 0xff)
            return v
        }
        val s = string(h, off, len).trim { it == ' ' || it == '\u0000' }
        return if (s.isEmpty()) 0 else s.toLong(8)
    }

    private fun parsePax(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        val bytes = text.toByteArray(Charsets.UTF_8)
        while (i < bytes.size) {
            var sp = i
            while (sp < bytes.size && bytes[sp] != ' '.code.toByte()) sp++
            val len = String(bytes, i, sp - i).toIntOrNull() ?: break
            if (len <= 0 || i + len > bytes.size) break
            val record = String(bytes, sp + 1, i + len - sp - 2, Charsets.UTF_8)
            record.indexOf('=').takeIf { it > 0 }?.let { out[record.substring(0, it)] = record.substring(it + 1) }
            i += len
        }
        return out
    }
}
