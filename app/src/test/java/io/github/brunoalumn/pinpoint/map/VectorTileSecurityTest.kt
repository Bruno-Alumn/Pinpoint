package io.github.brunoalumn.pinpoint.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorTileSecurityTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun varint(v: Long): ByteArray {
        val out = ArrayList<Byte>()
        var cur = v
        while (true) {
            if ((cur and 0x7FL.inv()) == 0L) {
                out += cur.toByte()
                break
            }
            out += ((cur and 0x7FL) or 0x80L).toByte()
            cur = cur ushr 7
        }
        return out.toByteArray()
    }
    private fun field(n: Int, body: ByteArray) = varint((n.toLong() shl 3) or 2L) + varint(body.size.toLong()) + body
    private fun string(n: Int, s: String) = field(n, s.toByteArray())

    @Test
    fun hugeGeometryCommandCountThrowsImmediatelyWithoutOom() {
        // Command id=1 (MoveTo) with count=500_000_000 — would OOM without remaining-bytes guard.
        val craftedGeom = varint((500_000_000L shl 3) or 1L) + bytes(0, 0)
        val tile = field(
            3,
            string(1, "water") +
                field(2, bytes(3 shl 3, 3) + field(4, craftedGeom)),
        )
        assertThrows(IllegalArgumentException::class.java) { VectorTile.decode(tile) }
    }

    @Test
    fun unknownGeometryCommandIdIsRejected() {
        // Command id=5 is not valid in MVT (only 1=MoveTo, 2=LineTo, 7=ClosePath).
        val badGeom = varint((1L shl 3) or 5L)
        val tile = field(
            3,
            string(1, "water") +
                field(2, bytes(3 shl 3, 3) + field(4, badGeom)),
        )
        assertThrows(IllegalArgumentException::class.java) { VectorTile.decode(tile) }
    }

    @Test
    fun truncatedSubmessageVarintCannotReadPastSubmessageEnd() {
        // Geometry sub-message ends mid-varint (continuation bit 0x80 set), followed by sibling layer bytes.
        val truncatedGeom = bytes(0x89)
        val tile = field(
            3,
            string(1, "water") +
                field(2, bytes(3 shl 3, 3) + field(4, truncatedGeom)) +
                string(3, "class") +
                field(4, string(1, "lake")),
        )
        assertThrows(IllegalArgumentException::class.java) { VectorTile.decode(tile) }
    }

    @Test
    fun oddLengthTagsListThrowsIllegalArgumentException() {
        val polygon = bytes(9, 6, 12, 18, 10, 12, 24, 44, 15)
        val tile = field(
            3,
            string(1, "water") +
                field(2, field(2, bytes(0)) + bytes(3 shl 3, 3) + field(4, polygon)) +
                string(3, "class") +
                field(4, string(1, "lake")),
        )
        assertThrows(IllegalArgumentException::class.java) { VectorTile.decode(tile) }
    }

    @Test
    fun outOfBoundsTagIndicesAreSafelyIgnored() {
        val polygon = bytes(9, 6, 12, 18, 10, 12, 24, 44, 15)
        // Tags reference key=99, val=99 (out of bounds) alongside valid key=0, val=0.
        val tile = field(
            3,
            string(1, "water") +
                field(2, field(2, bytes(99, 99, 0, 0)) + bytes(3 shl 3, 3) + field(4, polygon)) +
                string(3, "class") +
                field(4, string(1, "lake")),
        )
        val f = VectorTile.decode(tile)["water"].single()
        assertEquals("lake", f.kind)
        assertTrue(f.points.size == 6)
    }

    @Test
    fun isValidAcceptsValidMvtAndRejectsCorruptOrHtmlPayloads() {
        val polygon = bytes(9, 6, 12, 18, 10, 12, 24, 44, 15)
        val validTile = field(
            3,
            string(1, "water") +
                field(2, bytes(3 shl 3, 3) + field(4, polygon)),
        )
        assertTrue(VectorTile.isValid(validTile))
        assertTrue(OfflineTileDownloader.isValidTilePayload(TileSource.CLEAN_LIGHT, validTile))

        assertFalse(VectorTile.isValid(ByteArray(0)))
        assertFalse(VectorTile.isValid("<html>502 Bad Gateway</html>".toByteArray()))
        assertFalse(VectorTile.isValid("""{"error":"rate limited"}""".toByteArray()))
        assertFalse(VectorTile.isValid("   ".toByteArray()))
        // Layer missing name (field 1) is rejected.
        assertFalse(VectorTile.isValid(field(3, field(2, bytes(3 shl 3, 3)))))
        // Truncated varint length is rejected.
        assertFalse(VectorTile.isValid(bytes(0x1A, 0x80)))
    }

    @Test
    fun cumulativeFeaturePointCapWireTypesOverlongVarintsZeroExtentAndNameLanguage() {
        // 1. Cumulative MAX_FEATURE_POINTS (131_072) exceeded with real backing coordinate bytes.
        val moveCmd = varint((1L shl 3) or 1L) + bytes(0, 0)
        val lineCount = 131_072L
        val lineCmd = varint((lineCount shl 3) or 2L)
        val hugeGeom = ByteArray(moveCmd.size + lineCmd.size + (lineCount * 2).toInt())
        System.arraycopy(moveCmd, 0, hugeGeom, 0, moveCmd.size)
        System.arraycopy(lineCmd, 0, hugeGeom, moveCmd.size, lineCmd.size)
        val hugeTile = field(
            3,
            string(1, "water") + field(2, bytes(3 shl 3, 2) + field(4, hugeGeom)),
        )
        assertThrows(IllegalArgumentException::class.java) { VectorTile.decode(hugeTile) }

        // 2. Malformed protobuf framing: invalid wire types (3, 6, 7), overlong >64-bit varint, negative length, truncated fixed32/64.
        val malformedPayloads = listOf(
            bytes((1 shl 3) or 3), // deprecated start-group wire type
            bytes((1 shl 3) or 6), // invalid wire type 6
            bytes((1 shl 3) or 7), // invalid wire type 7
            bytes((1 shl 3) or 0) + ByteArray(11) { 0x80.toByte() }, // >64-bit varint
            bytes((3 shl 3) or 2) + bytes(0xFF, 0xFF, 0xFF, 0xFF, 0x0F), // negative int length
            bytes((1 shl 3) or 5, 1, 2), // truncated fixed32 (only 2 bytes)
            bytes((1 shl 3) or 1, 1, 2, 3, 4), // truncated fixed64 (only 4 bytes)
        )
        for (bad in malformedPayloads) {
            assertThrows(IllegalArgumentException::class.java) { VectorTile.decode(bad) }
            assertFalse(VectorTile.isValid(bad))
        }

        // 3. extent = 0 clamps safely (no divide-by-zero), and LineTo without prior MoveTo is dropped cleanly.
        val lineOnlyGeom = varint((1L shl 3) or 2L) + bytes(2, 2)
        val polygon = bytes(9, 6, 12, 18, 10, 12, 24, 44, 15)
        val zeroExtentTile = field(
            3,
            string(1, "water") +
                bytes((5 shl 3) or 0, 0) + // extent = 0
                field(2, bytes(3 shl 3, 2) + field(4, lineOnlyGeom)) +
                field(2, bytes(3 shl 3, 3) + field(4, polygon)),
        )
        val water = VectorTile.decode(zeroExtentTile)["water"]
        assertEquals(1, water.size)
        assertTrue(water.single().points.isNotEmpty())

        // 4. Legacy ISO-639 language codes normalize cleanly.
        assertEquals("he", nameLanguage("iw"))
        assertEquals("id", nameLanguage("in"))
        assertEquals("yi", nameLanguage("ji"))
        assertEquals("es", nameLanguage("es"))
    }
}
