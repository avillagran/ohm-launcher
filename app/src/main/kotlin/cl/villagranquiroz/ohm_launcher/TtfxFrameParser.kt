package cl.villagranquiroz.ohm_launcher

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream

data class TtfxCell(val symbol: String?, val color: Int)

/**
 * One decoded TTFX frame. Cells are stored in flat row-major arrays so a full
 * canvas (up to 120x160 cells at 30 fps) decodes without per-cell objects.
 */
class TtfxFrame internal constructor(
    val columns: Int,
    val rows: Int,
    private val symbols: Array<String?>,
    private val colors: IntArray,
) {
    val size: Int get() = symbols.size

    fun symbolAt(index: Int): String? = symbols[index]

    fun colorAt(index: Int): Int = colors[index]

    fun cell(column: Int, row: Int): TtfxCell {
        val index = row * columns + column
        return TtfxCell(symbols[index], colors[index])
    }
}

object TtfxFrameParser {
    private const val DEFAULT_COLOR = -1
    private const val CACHED_CODE_POINTS = 0x3000
    private const val MAX_INLINE_SGR_VALUES = 32

    /** Interned one-codepoint strings (ASCII, box drawing, blocks, braille).
     *  Racy initialization is benign: Strings are immutable and safely published. */
    private val symbolCache = arrayOfNulls<String>(CACHED_CODE_POINTS)

    fun parse(source: String): TtfxFrame {
        val length = source.length
        // Every cell consumes at least one char, so the source length bounds the cell count.
        val rawSymbols = arrayOfNulls<String>(length)
        val rawColors = IntArray(length)
        var lineStarts = IntArray(64)
        var lineCount = 1
        val sgrValues = IntArray(MAX_INLINE_SGR_VALUES)
        var count = 0
        var color = DEFAULT_COLOR
        var index = 0
        while (index < length) {
            val character = source[index]
            if (character == '\u001B' && index + 1 < length && source[index + 1] == '[') {
                val end = source.indexOf('m', index + 2)
                if (end >= 0) {
                    color = applySgr(source, index + 2, end, color, sgrValues)
                    index = end + 1
                    continue
                }
            }
            when (character) {
                '\n' -> {
                    if (lineCount == lineStarts.size) lineStarts = lineStarts.copyOf(lineCount * 2)
                    lineStarts[lineCount++] = count
                }
                '\r' -> Unit
                else -> {
                    val codePoint = source.codePointAt(index)
                    rawSymbols[count] = symbolFor(codePoint)
                    rawColors[count] = color
                    count++
                    index += Character.charCount(codePoint)
                    continue
                }
            }
            index++
        }
        var rows = lineCount
        while (rows > 1 && lineEnd(lineStarts, lineCount, count, rows - 1) == lineStarts[rows - 1]) rows--
        var columns = 0
        for (row in 0 until rows) {
            columns = maxOf(columns, lineEnd(lineStarts, lineCount, count, row) - lineStarts[row])
        }
        val symbols = arrayOfNulls<String>(columns * rows)
        val colors = IntArray(columns * rows)
        colors.fill(DEFAULT_COLOR)
        for (row in 0 until rows) {
            val from = lineStarts[row]
            val width = lineEnd(lineStarts, lineCount, count, row) - from
            System.arraycopy(rawSymbols, from, symbols, row * columns, width)
            System.arraycopy(rawColors, from, colors, row * columns, width)
        }
        return TtfxFrame(columns, rows, symbols, colors)
    }

    private fun lineEnd(lineStarts: IntArray, lineCount: Int, count: Int, row: Int): Int =
        if (row + 1 < lineCount) lineStarts[row + 1] else count

    private fun symbolFor(codePoint: Int): String? {
        if (codePoint == ' '.code) return null
        if (codePoint >= CACHED_CODE_POINTS) return String(Character.toChars(codePoint))
        return symbolCache[codePoint] ?: String(Character.toChars(codePoint)).also {
            symbolCache[codePoint] = it
        }
    }

    /** Parses `ESC[<params>m` in place; matches `split(';').mapNotNull(toIntOrNull)`. */
    private fun applySgr(source: String, start: Int, end: Int, current: Int, values: IntArray): Int {
        if (start == end) return DEFAULT_COLOR
        var size = 0
        var tokenStart = start
        while (tokenStart <= end) {
            var tokenEnd = source.indexOf(';', tokenStart)
            if (tokenEnd < 0 || tokenEnd > end) tokenEnd = end
            val value = parseInt(source, tokenStart, tokenEnd)
            if (value != null) {
                if (size == values.size) return applySgr(source.substring(start, end), current)
                values[size++] = value
            }
            tokenStart = tokenEnd + 1
        }
        return applySgr(values, size, current)
    }

    private fun parseInt(source: String, start: Int, end: Int): Int? {
        if (start >= end) return null
        var index = start
        var negative = false
        val first = source[index]
        if (first == '-' || first == '+') {
            if (end - start == 1) return null
            negative = first == '-'
            index++
        }
        var value = 0L
        while (index < end) {
            val digit = source[index] - '0'
            if (digit !in 0..9) return null
            value = value * 10 + digit
            if (value > Int.MAX_VALUE.toLong() + 1) return null
            index++
        }
        val signed = if (negative) -value else value
        return if (signed in Int.MIN_VALUE..Int.MAX_VALUE) signed.toInt() else null
    }

    private fun applySgr(raw: String, current: Int): Int {
        if (raw.isEmpty()) return DEFAULT_COLOR
        val values = raw.split(';').mapNotNull(String::toIntOrNull).toIntArray()
        return applySgr(values, values.size, current)
    }

    private fun applySgr(values: IntArray, size: Int, current: Int): Int {
        var color = current
        var index = 0
        while (index < size) {
            when (values[index]) {
                0, 39 -> color = DEFAULT_COLOR
                in 30..37 -> color = BASIC_COLORS[values[index] - 30]
                in 90..97 -> color = BRIGHT_COLORS[values[index] - 90]
                38 -> when {
                    index + 1 < size && values[index + 1] == 2 && index + 4 < size -> {
                        color = argb(values[index + 2], values[index + 3], values[index + 4])
                        index += 4
                    }
                    index + 1 < size && values[index + 1] == 5 && index + 2 < size -> {
                        color = xterm(values[index + 2])
                        index += 2
                    }
                }
            }
            index++
        }
        return color
    }

    private fun argb(red: Int, green: Int, blue: Int): Int =
        (0xFF shl 24) or (red.coerceIn(0, 255) shl 16) or
            (green.coerceIn(0, 255) shl 8) or blue.coerceIn(0, 255)

    private fun xterm(index: Int): Int {
        val value = index.coerceIn(0, 255)
        if (value < 8) return BASIC_COLORS[value]
        if (value < 16) return BRIGHT_COLORS[value - 8]
        if (value >= 232) {
            val gray = 8 + (value - 232) * 10
            return argb(gray, gray, gray)
        }
        val cube = value - 16
        val red = cube / 36
        val green = cube / 6 % 6
        val blue = cube % 6
        fun component(part: Int) = if (part == 0) 0 else 55 + part * 40
        return argb(component(red), component(green), component(blue))
    }

    private val BASIC_COLORS = intArrayOf(
        argb(0, 0, 0), argb(205, 49, 49), argb(13, 188, 121), argb(229, 229, 16),
        argb(36, 114, 200), argb(188, 63, 188), argb(17, 168, 205), argb(229, 229, 229),
    )
    private val BRIGHT_COLORS = intArrayOf(
        argb(102, 102, 102), argb(241, 76, 76), argb(35, 209, 139), argb(245, 245, 67),
        argb(59, 142, 234), argb(214, 112, 214), argb(41, 184, 219), argb(255, 255, 255),
    )
}

class TtfxFrameReader(source: InputStream) {
    // Process pipes are unbuffered on Android; the header is read byte by byte.
    private val input: InputStream =
        if (source is BufferedInputStream) source else BufferedInputStream(source, 64 * 1024)

    fun next(): String? {
        val header = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte < 0) return if (header.isEmpty()) null else throw EOFException("truncated frame header")
            if (byte == '\n'.code) break
            header.append(byte.toChar())
        }
        val length = header.toString().toIntOrNull() ?: throw IllegalArgumentException("invalid frame length")
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(data, offset, length - offset)
            if (count < 0) throw EOFException("truncated frame body")
            offset += count
        }
        if (input.read() != '\n'.code) throw IllegalArgumentException("missing frame separator")
        return data.toString(Charsets.UTF_8).removeSuffix("\n")
    }
}
