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
}
