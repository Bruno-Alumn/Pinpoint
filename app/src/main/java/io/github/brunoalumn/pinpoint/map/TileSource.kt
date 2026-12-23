package io.github.brunoalumn.pinpoint.map

import io.github.brunoalumn.pinpoint.data.MapLayer
import kotlin.math.log2
import kotlin.math.roundToInt

/** A public tile server that needs no API key. */
enum class TileSource(
    val id: String,
    val minZoom: Int,
    val maxZoom: Int,
    /**
     * Size to draw a tile at, in dp. The picture servers only have 256 px tiles, so for them this
     * trades sharpness against label size on dense screens.
     */
    private val tileDp: Double,
    /** Set when the server sends shapes, which Pinpoint paints in these colours itself. */
    val palette: Palette? = null,
) {
    CLEAN_LIGHT("clean", 0, 20, MapPainter.TILE_DP, Palette.LIGHT),
    CLEAN_DARK("clean", 0, 20, MapPainter.TILE_DP, Palette.DARK),
    IMAGERY("imagery", 0, 19, 128.0),
    IMAGERY_LABELS("imagery-labels", 0, 19, 176.0),
    TOPO("topo", 0, 17, 176.0);

    /** The tile level that looks best when the map is at [zoom], where level 0 is 256 dp wide. */
    fun level(zoom: Double): Int = (zoom + log2(256.0 / tileDp)).roundToInt().coerceIn(minZoom, maxZoom)

    /** The deepest level the server has. Shapes stay sharp when enlarged beyond it. */
    val deepest: Int get() = if (palette != null) 14 else maxZoom

    fun url(z: Int, x: Int, y: Int): String = when (this) {
        CLEAN_LIGHT, CLEAN_DARK -> "https://tiles.openfreemap.org/planet/latest/$z/$x/$y.pbf"
        // blankTile=false gives a 404 where there is no imagery instead of a grey notice.
        IMAGERY -> "$ESRI/World_Imagery/MapServer/tile/$z/$y/$x?blankTile=false"
        IMAGERY_LABELS -> "$ESRI/Reference/World_Boundaries_and_Places/MapServer/tile/$z/$y/$x"
        TOPO -> "https://${"abc"[(x + y) % 3]}.tile.opentopomap.org/$z/$x/$y.png"
    }

    private companion object {
        const val ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services"
    }
}

/** Who made a map, and where to read about it. */
data class Credit(val text: String, val url: String)

val MapLayer.sources: List<TileSource>
    get() = when (this) {
        MapLayer.STANDARD -> listOf(TileSource.CLEAN_LIGHT)
        MapLayer.DARK -> listOf(TileSource.CLEAN_DARK)
        MapLayer.SATELLITE -> listOf(TileSource.IMAGERY, TileSource.IMAGERY_LABELS)
        MapLayer.TERRAIN -> listOf(TileSource.TOPO)
    }

val MapLayer.label: String
    get() = when (this) {
        MapLayer.STANDARD -> "Light"
        MapLayer.DARK -> "Dark"
        MapLayer.SATELLITE -> "Satellite"
        MapLayer.TERRAIN -> "Terrain"
    }

val MapLayer.isDark: Boolean get() = this == MapLayer.DARK || this == MapLayer.SATELLITE

val MapLayer.credits: List<Credit>
    get() = when (this) {
        MapLayer.STANDARD, MapLayer.DARK -> listOf(
            Credit("OpenFreeMap", "https://openfreemap.org"),
            Credit("© OpenMapTiles", "https://www.openmaptiles.org/"),
            Credit("Data from OpenStreetMap", "https://www.openstreetmap.org/copyright"),
        )
        MapLayer.SATELLITE ->
            listOf(Credit("Imagery © Esri, Maxar, Earthstar Geographics", "https://www.esri.com/en-us/legal/terms/data-attributions"))
        MapLayer.TERRAIN ->
            listOf(Credit("© OpenStreetMap contributors, SRTM · © OpenTopoMap (CC-BY-SA)", "https://opentopomap.org/about"))
    }
