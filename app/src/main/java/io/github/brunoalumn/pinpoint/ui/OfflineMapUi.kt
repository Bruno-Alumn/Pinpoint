package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.pinpoint.data.CacheStats
import io.github.brunoalumn.pinpoint.data.MapLayer
import io.github.brunoalumn.pinpoint.data.OfflineDetail
import io.github.brunoalumn.pinpoint.data.OfflineRegion
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.map.CacheBucket
import io.github.brunoalumn.pinpoint.map.OfflineDownloadProgress
import io.github.brunoalumn.pinpoint.map.OfflineMapCache
import io.github.brunoalumn.pinpoint.map.OfflineRegionPlan
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import kotlin.math.abs

/**
 * Offline region download section embedded inside the Map Layers sheet.
 * Estimates tiles and download size for the visible map area and displays live progress.
 */
@Composable
fun OfflineAreaSheetSection(
    vm: MainViewModel,
    activeLayer: MapLayer,
    settings: Settings,
    onManageCache: () -> Unit,
) {
    val prefs by vm.store.prefs.collectAsStateWithLifecycle()
    val download = vm.offlineDownload
    val stats = vm.cacheStats
    val limitMb = OfflineMapCache.clampCacheLimitMb(settings.mapCacheLimitMb)
    val limitBytes = OfflineMapCache.limitBytes(limitMb)
    var plan by remember { mutableStateOf<OfflineRegionPlan?>(null) }
    var estimating by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) { vm.refreshCacheStats() }
    LaunchedEffect(activeLayer, vm.offlineDetail, download?.active) {
        if (download?.active != true) {
            estimating = true
            plan = vm.planOfflineArea(activeLayer, vm.offlineDetail)
            estimating = false
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Offline map", style = MaterialTheme.typography.titleMedium)
            Text(
                "${Format.bytes(stats.totalBytes)} / $limitMb MB",
                style = MaterialTheme.typography.labelMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))

        if (download != null && download.active) {
            OfflineProgressCard(download, onCancel = vm::cancelOfflineDownload)
        } else {
            Segmented(
                options = OfflineDetail.entries.map { it to it.label },
                selected = vm.offlineDetail,
                onSelect = { vm.offlineDetail = it },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            OfflinePlanSummary(
                plan = plan,
                estimating = estimating,
                activeLayer = activeLayer,
                stats = stats,
                limitMb = limitMb,
                limitBytes = limitBytes,
            )
            Spacer(Modifier.height(12.dp))
            val currentPlan = plan
            val alreadySaved = currentPlan != null && !currentPlan.exceedsLimit && currentPlan.totalTiles > 0 && currentPlan.toDownload == 0
            val canDownload = currentPlan != null && !currentPlan.exceedsLimit && currentPlan.toDownload > 0
            PrimaryButton(
                text = if (alreadySaved) "Visible area saved" else "Download visible area",
                icon = if (alreadySaved) Icons.Rounded.CheckCircle else Icons.Rounded.CloudDownload,
                onClick = { vm.startOfflineDownload(activeLayer, vm.offlineDetail) },
                modifier = Modifier.fillMaxWidth(),
                enabled = canDownload,
            )
        }

        Spacer(Modifier.height(6.dp))
        val regionCount = prefs.offlineRegions.size
        val manageLabel = if (regionCount > 0) {
            "Manage cache · $regionCount saved ${if (regionCount == 1) "area" else "areas"}"
        } else {
            "Manage cache & storage"
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            AccentTextButton(manageLabel, onManageCache)
        }
    }
}

@Composable
private fun OfflineProgressCard(progress: OfflineDownloadProgress, onCancel: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
                    Text(
                        "Downloading ${progress.regionName}",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${progress.completed} / ${progress.total} tiles · ${Format.bytes(progress.bytesDownloaded)}",
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "${(progress.fraction * 100f).toInt()}%",
                    style = MaterialTheme.typography.titleSmall.tabular,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { progress.fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(12.dp))
            SecondaryButton("Cancel download", onCancel, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun OfflinePlanSummary(
    plan: OfflineRegionPlan?,
    estimating: Boolean,
    activeLayer: MapLayer,
    stats: CacheStats,
    limitMb: Int,
    limitBytes: Long,
) {
    if (plan == null) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (estimating) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            }
            Text(
                if (estimating) "Estimating visible area…" else "Move or zoom the map to estimate this area",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    val extra = MaterialTheme.extra
    when {
        plan.totalTiles == 0 -> Text(
            "No tiles available for this view",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        plan.exceedsLimit -> Surface(
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            shape = MaterialTheme.shapes.medium,
            color = extra.pausedContainer,
            contentColor = extra.onPausedContainer,
            border = BorderStroke(1.dp, extra.paused.copy(alpha = 0.35f)),
        ) {
            Row(
                Modifier.padding(12.dp).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.WarningAmber, null, Modifier.size(20.dp), tint = extra.paused)
                Text(
                    "Area too large (${plan.totalTiles} tiles, max ${plan.maxAllowedTiles}). Zoom in closer or pick Overview.",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = extra.onPausedContainer,
                )
            }
        }

        plan.toDownload == 0 -> Surface(
            modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            shape = MaterialTheme.shapes.medium,
            color = extra.live.copy(alpha = if (extra.dark) 0.16f else 0.12f),
            border = BorderStroke(1.dp, extra.live.copy(alpha = 0.35f)),
        ) {
            Row(
                Modifier.padding(12.dp).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(20.dp), tint = extra.live)
                Column {
                    Text(
                        "All ${plan.totalTiles} tiles are already cached",
                        style = MaterialTheme.typography.bodyMedium.tabular,
                    )
                    Text(
                        "${OfflineMapCache.offlineLayerLabel(activeLayer)} · ${plan.zoomLabel}",
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        else -> Column(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val cachedSuffix = if (plan.alreadyCached > 0) " · ${plan.alreadyCached} cached" else ""
            Text(
                "${OfflineMapCache.offlineLayerLabel(activeLayer)} · ${plan.zoomLabel} · ${plan.toDownload} tiles (~${Format.bytes(plan.estimatedDownloadBytes)})$cachedSuffix",
                style = MaterialTheme.typography.bodySmall.tabular,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (plan.coversBothLightAndDark) {
                Text(
                    "Vector tiles work offline in both Light and Dark maps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (stats.totalBytes + plan.estimatedDownloadBytes > limitBytes) {
                Text(
                    "Exceeds your $limitMb MB cache limit — older tiles will be evicted, or raise the limit in Settings.",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = extra.paused,
                )
            }
        }
    }
}

/** Compact floating pill shown on the map while an offline download runs with the Layers sheet closed. */
@Composable
fun OfflineDownloadPill(
    progress: OfflineDownloadProgress,
    onClick: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Panel(modifier = modifier, shape = CircleShape) {
        Row(
            Modifier
                .heightIn(min = 44.dp)
                .clickable(role = Role.Button, onClickLabel = "Show offline download progress", onClick = onClick)
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                progress = { progress.fraction },
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant,
            )
            Text(
                "Saving offline · ${progress.completed}/${progress.total}",
                Modifier.padding(start = 8.dp, end = 2.dp),
                style = MaterialTheme.typography.labelMedium.tabular,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = "Cancel offline download", onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, "Cancel", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Storage & Offline Maps card content for SettingsScreen. */
@Composable
fun StorageAndOfflineContent(
    vm: MainViewModel,
    settings: Settings,
    regions: List<OfflineRegion>,
    onClearBucket: (CacheBucket) -> Unit,
    onClearAll: () -> Unit,
) {
    val stats = vm.cacheStats
    val limitMb = OfflineMapCache.clampCacheLimitMb(settings.mapCacheLimitMb)
    val limitBytes = OfflineMapCache.limitBytes(limitMb)
    val fraction = if (limitBytes <= 0L) 0f else (stats.totalBytes.toFloat() / limitBytes.toFloat()).coerceIn(0f, 1f)
    val selectedOption = remember(limitMb) {
        OfflineMapCache.CACHE_LIMIT_OPTIONS_MB.minBy { abs(it - limitMb) }
    }

    LaunchedEffect(Unit) { vm.refreshCacheStats() }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
                Text("Map cache", style = MaterialTheme.typography.bodyLarge)
                val tilesSuffix = if (stats.tileCount > 0) " · ${stats.tileCount} tiles" else ""
                Text(
                    "${Format.bytes(stats.totalBytes)} of $limitMb MB$tilesSuffix",
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AccentTextButton("Clear all", onClearAll, enabled = stats.totalBytes > 0L)
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
            color = if (fraction >= 0.9f) MaterialTheme.extra.paused else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }

    val nonEmptyBuckets = CacheBucket.entries.filter { it.bytesIn(stats) > 0L }
    if (nonEmptyBuckets.isNotEmpty()) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        nonEmptyBuckets.forEachIndexed { index, bucket ->
            if (index > 0) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            val bucketBytes = bucket.bytesIn(stats)
            val bucketCount = bucket.countIn(stats)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
                    Text(bucket.label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${Format.bytes(bucketBytes)} · $bucketCount tiles · ${bucket.detail}",
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AccentTextButton("Clear", { onClearBucket(bucket) })
            }
        }
    }

    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
        Text("Cache size limit", style = MaterialTheme.typography.bodyLarge)
        Text(
            "Older tiles are evicted automatically when the cache reaches this limit",
            Modifier.padding(top = 2.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Segmented(
            options = OfflineMapCache.CACHE_LIMIT_OPTIONS_MB.map { it to "$it MB" },
            selected = selectedOption,
            onSelect = vm::updateMapCacheLimit,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = vm::openOfflineDownload)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
            Text("Download visible map area", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (regions.isEmpty()) "Pre-cache the current view for offline use"
                else "${regions.size} saved offline ${if (regions.size == 1) "area" else "areas"}",
                style = MaterialTheme.typography.bodySmall.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AccentTextButton("Download", vm::openOfflineDownload)
    }

    if (regions.isNotEmpty()) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        regions.forEachIndexed { index, region ->
            if (index > 0) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            val dateText = Format.backupDate(region.savedAt)
            val detailParts = buildList {
                add(OfflineMapCache.offlineLayerLabel(region.layer))
                add(if (region.minZoom == region.maxZoom) "z${region.minZoom}" else "z${region.minZoom}–${region.maxZoom}")
                add(Format.bytes(region.bytes))
                if (dateText != null) add(dateText)
            }
            ListRow(
                icon = Icons.Rounded.Map,
                title = region.name,
                detail = detailParts.joinToString(" · "),
                onClick = { vm.focusOfflineRegion(region) },
                tint = MaterialTheme.colorScheme.primary,
                clickLabel = "Show ${region.name} on map",
                trailing = {
                    PlainIconButton(
                        Icons.Rounded.DeleteOutline,
                        "Remove ${region.name}",
                        { vm.deleteOfflineRegion(region.id) },
                    )
                },
            )
        }
    }
}
