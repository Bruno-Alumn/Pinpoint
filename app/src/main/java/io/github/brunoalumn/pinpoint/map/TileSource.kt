package io.github.brunoalumn.pinpoint.map

import io.github.brunoalumn.pinpoint.data.MapLayer
import kotlin.math.log2
import kotlin.math.roundToInt

/** A public raster tile server that needs no API key. */
enum class TileSource(
    val id: String,
    val minZoom: Int,
    val maxZoom: Int,
    /**
     * Size to draw a tile at, in dp. These servers only have 256 px tiles, so this trades
     * sharpness against label size on dense screens.
     */
    private val tileDp: Double,
) {
    OSM("osm", 0, 19, 176.0),
    IMAGERY("imagery", 0, 19, 128.0),
    IMAGERY_LABELS("imagery-labels", 0, 19, 176.0),
    TOPO("topo", 0, 17, 176.0);

    /** The tile level that looks best when the map is at [zoom], where level 0 is 256 dp wide. */
    fun level(zoom: Double): Int = (zoom + log2(256.0 / tileDp)).roundToInt().coerceIn(minZoom, maxZoom)

    fun url(z: Int, x: Int, y: Int): String = when (this) {
        OSM -> "https://tile.openstreetmap.org/$z/$x/$y.png"
        // blankTile=false gives a 404 where there is no imagery instead of a grey notice.
        IMAGERY -> "$ESRI/World_Imagery/MapServer/tile/$z/$y/$x?blankTile=false"
        IMAGERY_LABELS -> "$ESRI/Reference/World_Boundaries_and_Places/MapServer/tile/$z/$y/$x"
        TOPO -> "https://${"abc"[(x + y) % 3]}.tile.opentopomap.org/$z/$x/$y.png"
    }

    private companion object {
        const val ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services"
    }
}

data class Credit(val text: String, val url: String)

val MapLayer.sources: List<TileSource>
    get() = when (this) {
        MapLayer.STANDARD, MapLayer.DARK -> listOf(TileSource.OSM)
        MapLayer.SATELLITE -> listOf(TileSource.IMAGERY, TileSource.IMAGERY_LABELS)
        MapLayer.TERRAIN -> listOf(TileSource.TOPO)
    }

val MapLayer.label: String
    get() = when (this) {
        MapLayer.STANDARD -> "Standard"
        MapLayer.DARK -> "Dark"
        MapLayer.SATELLITE -> "Satellite"
        MapLayer.TERRAIN -> "Terrain"
    }

val MapLayer.isDark: Boolean get() = this == MapLayer.DARK || this == MapLayer.SATELLITE

val MapLayer.credit: Credit
    get() = when (this) {
        MapLayer.STANDARD, MapLayer.DARK ->
            Credit("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright")
        MapLayer.SATELLITE ->
            Credit("Imagery © Esri, Maxar, Earthstar Geographics", "https://www.esri.com/en-us/legal/terms/data-attributions")
        MapLayer.TERRAIN ->
            Credit("© OpenStreetMap contributors, SRTM · © OpenTopoMap (CC-BY-SA)", "https://opentopomap.org/about")
    }
