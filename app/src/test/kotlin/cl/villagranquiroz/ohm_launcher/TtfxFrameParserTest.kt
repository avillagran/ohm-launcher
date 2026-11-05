package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class TtfxFrameParserTest {
    @Test
    fun parsesTrueColorAnsiIntoFixedGridCells() {
        val frame = TtfxFrameParser.parse(" A\u001B[38;2;10;20;30m█\u001B[0m \n B  ")

        assertEquals(4, frame.columns)
        assertEquals(2, frame.rows)
        assertNull(frame.cell(0, 0).symbol)
        assertEquals("A", frame.cell(1, 0).symbol)
        assertEquals("█", frame.cell(2, 0).symbol)
        assertEquals(0xFF0A141E.toInt(), frame.cell(2, 0).color)
        assertEquals("B", frame.cell(1, 1).symbol)
    }

    @Test
    fun padsRaggedLinesAndDropsTrailingEmptyLines() {
        val frame = TtfxFrameParser.parse("ab\r\nabcd\n\n\n")

        assertEquals(4, frame.columns)
        assertEquals(2, frame.rows)
        assertEquals(8, frame.size)
        assertEquals("b", frame.cell(1, 0).symbol)
        assertNull(frame.cell(2, 0).symbol)
        assertEquals(-1, frame.cell(3, 0).color)
        assertEquals("d", frame.cell(3, 1).symbol)
    }

    @Test
    fun keepsAnEmptyFrameAsOneEmptyRow() {
        val frame = TtfxFrameParser.parse("")

        assertEquals(0, frame.columns)
        assertEquals(1, frame.rows)
    }

    @Test
    fun decodesPaletteResetsAndMalformedParameters() {
        val frame = TtfxFrameParser.parse(
            "\u001B[31mA\u001B[38;5;196mB\u001B[mC\u001B[;x;38;;2;1;2;3mD\u001B[94;39mE",
        )

        assertEquals(0xFFCD3131.toInt(), frame.cell(0, 0).color)
        assertEquals(0xFFFF0000.toInt(), frame.cell(1, 0).color)
        assertEquals(-1, frame.cell(2, 0).color)
        assertEquals(0xFF010203.toInt(), frame.cell(3, 0).color)
        assertEquals(-1, frame.cell(4, 0).color)
    }

    @Test
    fun handlesAstralSymbolsAndOversizedParameterLists() {
        val manyResets = List(40) { "0" }.joinToString(";")
        val frame = TtfxFrameParser.parse("\u001B[$manyResets;32m😀\u001B[99999999999;33m⣿")

        assertEquals(2, frame.columns)
        assertEquals("😀", frame.cell(0, 0).symbol)
        assertEquals(0xFF0DBC79.toInt(), frame.cell(0, 0).color)
        assertEquals("⣿", frame.cell(1, 0).symbol)
        assertEquals(0xFFE5E510.toInt(), frame.cell(1, 0).color)
    }

    @Test
    fun readsLengthPrefixedFramesAcrossExactByteBoundaries() {
        val bytes = "5\nhello\n5\nworld\n".toByteArray()
        val reader = TtfxFrameReader(ByteArrayInputStream(bytes))

        assertEquals("hello", reader.next())
        assertEquals("world", reader.next())
        assertNull(reader.next())
    }
}
