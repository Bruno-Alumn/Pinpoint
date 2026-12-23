package io.github.brunoalumn.pinpoint

import io.github.brunoalumn.pinpoint.map.Feature
import io.github.brunoalumn.pinpoint.map.TileKey
import io.github.brunoalumn.pinpoint.map.TileSource
import io.github.brunoalumn.pinpoint.map.VectorTile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorTileTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun field(n: Int, body: ByteArray) = bytes(n shl 3 or 2, body.size) + body
    private fun string(n: Int, s: String) = field(n, s.toByteArray())

    /** The polygon from the Mapbox Vector Tile specification: 3,6 8,12 20,34. */
    private val polygon = bytes(9, 6, 12, 18, 10, 12, 24, 44, 15)

    private fun layer(name: String, extent: ByteArray = byteArrayOf()) = field(
        3,
        string(1, name) +
            field(2, field(2, bytes(0, 0, 1, 1)) + bytes(3 shl 3, 3) + field(4, polygon)) +
            string(3, "class") + string(3, "rank") +
            field(4, string(1, "lake")) + field(4, bytes(4 shl 3, 7)) + extent,
    )

    @Test
    fun readsShapesAndTags() {
        val f = VectorTile.decode(layer("water"))["water"].single()
        assertEquals(Feature.AREA, f.type)
        assertArrayEquals(shortArrayOf(3, 6, 8, 12, 20, 34), f.points)
        assertArrayEquals(intArrayOf(0), f.parts)
        assertEquals(3, f.end(0))
        assertEquals("lake", f.kind)
        assertEquals(7, f.number("rank"))
        assertEquals(listOf(3, 6, 20, 34), listOf(f.minX, f.minY, f.maxX, f.maxY))
    }

    @Test
    fun scalesOtherExtents() {
        // 2048 as a varint.
        val f = VectorTile.decode(layer("water", bytes(5 shl 3, 0x80, 0x10)))["water"].single()
        assertArrayEquals(shortArrayOf(6, 12, 16, 24, 40, 68), f.points)
    }

    @Test
    fun skipsLayersThatAreNotDrawn() = assertTrue(VectorTile.decode(layer("poi"))["poi"].isEmpty())

    @Test
    fun emptyTileIsFine() = assertTrue(VectorTile.decode(byteArrayOf())["water"].isEmpty())

    @Test
    fun refusesBrokenTiles() {
        val whole = layer("water")
        assertThrows(IllegalArgumentException::class.java) { VectorTile.decode(whole.copyOf(whole.size - 5)) }
        assertThrows(IllegalArgumentException::class.java) { VectorTile.decode("<html>".toByteArray()) }
    }

    @Test
    fun deepTilesComeFromTheirAncestor() {
        val key = TileKey(TileSource.CLEAN_LIGHT, 16, 32093, 24698)
        assertEquals(TileKey(TileSource.CLEAN_LIGHT, 14, 8023, 6174), key.data)
        assertEquals(key.data, key.data.data)
        // Both colours share one download.
        assertEquals(key.data.path, key.copy(source = TileSource.CLEAN_DARK).data.path)
    }
}
