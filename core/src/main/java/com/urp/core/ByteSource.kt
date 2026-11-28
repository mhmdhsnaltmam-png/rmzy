package com.urp.core

import java.io.InputStream
import java.io.OutputStream

/** مصدر بايتات متدفق مع نافذة نظر مسبق (peek). يعمل مع الملفات وتدفق dd. */
class ByteSource(
    private val input: InputStream,
    private val total: Long = Long.MAX_VALUE,
    capacity: Int = 4 shl 20,
) {
    private val buf = ByteArray(capacity)
    private var start = 0
    private var end = 0
    private var eof = false

    var position = 0L
        private set

    fun available(): Int = end - start

    fun remaining(): Long = if (total == Long.MAX_VALUE) Long.MAX_VALUE else total - position

    fun ensure(n: Int): Boolean {
        require(n <= buf.size)
        if (end - start >= n) return true
        if (start > 0) {
            System.arraycopy(buf, start, buf, 0, end - start)
            end -= start
            start = 0
        }
        while (end < n && !eof) {
            val r = input.read(buf, end, buf.size - end)
            if (r < 0) eof = true else end += r
        }
        return end >= n
    }

    fun peek(i: Int): Int = buf[start + i].toInt() and 0xFF

    fun skip(n: Int) {
        start += n
        position += n
    }

    fun read(): Int {
        if (!ensure(1)) return -1
        val v = peek(0)
        skip(1)
        return v
    }

    fun copyTo(sink: OutputStream, n: Long): Long {
        var left = n
        while (left > 0) {
            if (!ensure(1)) break
            val chunk = minOf(left, available().toLong()).toInt()
            sink.write(buf, start, chunk)
            skip(chunk)
            left -= chunk
        }
        return n - left
    }

    /** يتجاوز بايتات دون كتابتها. يحترم الحجم الكلي المعروف حتى لا يخدعنا skip() عند نهاية الملف. */
    fun discard(n: Long): Long {
        var left = minOf(n, remaining())
        val want = left
        val a = minOf(left, available().toLong()).toInt()
        start += a
        position += a
        left -= a
        while (left > 0) {
            val s = input.skip(left)
            if (s > 0) {
                position += s
                left -= s
            } else {
                if (input.read() < 0) break
                position++
                left--
            }
        }
        return want - left
    }

    fun readBytes(n: Int): ByteArray {
        val out = ByteArray(n)
        var o = 0
        while (o < n) {
            if (!ensure(1)) break
            val k = minOf(n - o, available())
            System.arraycopy(buf, start, out, o, k)
            skip(k)
            o += k
        }
        return if (o == n) out else out.copyOf(o)
    }

    /** يتقدم حتى أقرب موضع محتمل لبداية ملف. يعيد false عند نهاية التدفق. */
    fun advanceToCandidate(first: BooleanArray): Boolean {
        while (true) {
            if (!ensure(16)) return false
            val limit = end - 16
            var i = start
            while (i <= limit) {
                val b = buf[i].toInt() and 0xFF
                if (first[b] || buf[i + 4] == 0x66.toByte()) break
                i++
            }
            position += (i - start)
            start = i
            if (i <= limit) return true
        }
    }
}
