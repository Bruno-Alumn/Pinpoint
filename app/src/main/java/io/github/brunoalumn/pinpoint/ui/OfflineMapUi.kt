package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
    val regions = vm.shownRegions(prefs.offlineRegions)
    val download = vm.offlineDownload
    val stats = vm.cacheStats
    val limitMb = OfflineMapCache.clampCacheLimitMb(settings.mapCacheLimitMb)
    val limitBytes = OfflineMapCache.limitBytes(limitMb)
    var plan by remember { mutableStateOf<OfflineRegionPlan?>(null) }
    var kept by remember { mutableStateOf(false) }
    var room by remember { mutableStateOf(true) }
    var estimating by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) { vm.refreshCacheStats() }
    LaunchedEffect(activeLayer, vm.offlineDetail, download?.active, regions) {
        if (download?.active != true) {
            estimating = true
            val planned = vm.planOfflineArea(activeLayer, vm.offlineDetail)
            kept = planned != null && planned.toDownload == 0 && vm.isAreaSaved(planned, regions)
            room = planned == null || vm.hasRoomFor(planned, regions)
            plan = planned
            estimating = false
        }
    }

    val fontScale = LocalDensity.current.fontScale
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        if (fontScale >= 1.35f) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Offline map",
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    "${Format.bytes(stats.totalBytes)} / $limitMb MB",
                    style = MaterialTheme.typography.labelMedium.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Offline map",
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    "${Format.bytes(stats.totalBytes)} / $limitMb MB",
                    style = MaterialTheme.typography.labelMedium.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                kept = kept,
                estimating = estimating,
                stats = stats,
                limitMb = limitMb,
                limitBytes = limitBytes,
            )
            Spacer(Modifier.height(12.dp))
            val currentPlan = plan
            val complete = currentPlan != null && !currentPlan.exceedsLimit && currentPlan.totalTiles > 0 && currentPlan.toDownload == 0
            val alreadySaved = complete && kept
            val full = !room
            if (full && !alreadySaved) {
                Text(
                    "You have ${regions.size} saved areas, which is the most Pinpoint keeps. Remove one first.",
                    Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.extra.onPausedContainer,
                )
            }
            val canDownload = !full && !alreadySaved && currentPlan != null && !currentPlan.exceedsLimit && currentPlan.totalTiles > 0
            PrimaryButton(
                text = when {
                    alreadySaved -> "Visible area saved"
                    complete -> "Save visible area"
                    else -> "Download visible area"
                },
                icon = if (alreadySaved) Icons.Rounded.CheckCircle else Icons.Rounded.CloudDownload,
                onClick = { vm.startOfflineDownload(activeLayer, vm.offlineDetail) },
                modifier = Modifier.fillMaxWidth(),
                enabled = canDownload,
                maxLines = 2,
            )
        }

        Spacer(Modifier.height(6.dp))
        val regionCount = regions.size
        val manageLabel = if (regionCount > 0) {
            "Manage offline maps · $regionCount saved ${if (regionCount == 1) "area" else "areas"}"
        } else {
            "Manage offline maps"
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
                        Format.bytes(progress.bytesDownloaded),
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
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(12.dp))
            SecondaryButton("Cancel download", onCancel, Modifier.fillMaxWidth(), maxLines = 2)
        }
    }
}

@Composable
private fun OfflinePlanSummary(
    plan: OfflineRegionPlan?,
    kept: Boolean,
    estimating: Boolean,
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
            "No map to download for this view",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        plan.exceedsLimit -> Text(
            "This area is too large to download. Zoom in or choose less detail.",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        plan.toDownload == 0 -> Text(
            if (kept) "Available without a connection" else "Already cached. Save it to keep it from being cleared.",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        else -> Column(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                (if (plan.estimatedDownloadBytes < 100 * 1024) "Less than ${Format.bytes(100 * 1024)}" else "About ${Format.bytes(plan.estimatedDownloadBytes)}") + if (plan.coversBothLightAndDark) ", for the light and dark map" else "",
                style = MaterialTheme.typography.bodyMedium.tabular,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (stats.totalBytes + plan.estimatedDownloadBytes > limitBytes) {
                Text(
                    if (stats.savedBytes + plan.estimatedDownloadBytes > limitBytes) {
                        "Not enough room in your $limitMb MB cache limit. Remove a saved area or raise the limit in Settings."
                    } else {
                        "This goes over the $limitMb MB limit, so older map parts that are not saved will be removed."
                    },
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = extra.onPausedContainer,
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
                "Saving offline · ${(progress.fraction * 100f).toInt()}%",
                Modifier.weight(1f, fill = false).padding(start = 8.dp, end = 2.dp),
                style = MaterialTheme.typography.labelMedium.tabular,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = "Cancel offline download" }
                    .clickable(role = Role.Button, onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Offline maps card content for SettingsScreen. */
@Composable
fun StorageAndOfflineContent(
    vm: MainViewModel,
    settings: Settings,
    regions: List<OfflineRegion>,
    onClearBucket: (CacheBucket) -> Unit,
    onClear: () -> Unit,
) {
    val stats = vm.cacheStats
    val limitMb = OfflineMapCache.clampCacheLimitMb(settings.mapCacheLimitMb)
    val limitBytes = OfflineMapCache.limitBytes(limitMb)
    val fraction = if (limitBytes <= 0L) 0f else (stats.totalBytes.toFloat() / limitBytes.toFloat()).coerceIn(0f, 1f)
    val selectedOption = remember(limitMb) {
        OfflineMapCache.CACHE_LIMIT_OPTIONS_MB.minBy { abs(it - limitMb) }
    }

    LaunchedEffect(Unit) { vm.refreshCacheStats() }

    val fontScale = LocalDensity.current.fontScale
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stack = fontScale >= 1.45f || maxWidth < 300.dp
            if (stack) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text("Map cache", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${Format.bytes(stats.totalBytes)} of $limitMb MB",
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        RowAction("Clear", onClear, enabled = stats.totalBytes > stats.savedBytes)
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
                        Text("Map cache", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${Format.bytes(stats.totalBytes)} of $limitMb MB",
                            style = MaterialTheme.typography.bodySmall.tabular,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RowAction("Clear", onClear, enabled = stats.totalBytes > stats.savedBytes)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).clearAndSetSemantics {},
            color = if (fraction >= 0.9f) MaterialTheme.extra.paused else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }

    val nonEmptyBuckets = CacheBucket.entries.filter { it.bytesIn(stats) > 0L }
    // A single one is the whole cache, which the row above already covers.
    if (nonEmptyBuckets.size > 1) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        nonEmptyBuckets.forEachIndexed { index, bucket ->
            if (index > 0) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            val bucketBytes = bucket.bytesIn(stats)
            val clearEnabled = bucketBytes > stats.savedBytesFor(bucket.prefixes)
            val clearDesc = "Clear ${bucket.label} cache"
            BoxWithConstraints(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val stack = fontScale >= 1.45f || maxWidth < 300.dp
                if (stack) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                            Text(bucket.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${Format.bytes(bucketBytes)} · ${bucket.detail}",
                                style = MaterialTheme.typography.bodySmall.tabular,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            RowAction("Clear", { onClearBucket(bucket) }, enabled = clearEnabled, description = clearDesc)
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 8.dp).semantics(mergeDescendants = true) {}) {
                            Text(bucket.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${Format.bytes(bucketBytes)} · ${bucket.detail}",
                                style = MaterialTheme.typography.bodySmall.tabular,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        RowAction("Clear", { onClearBucket(bucket) }, enabled = clearEnabled, description = clearDesc)
                    }
                }
            }
        }
    }

    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
        Text("Cache size limit", style = MaterialTheme.typography.bodyLarge)
        Text(
            if (regions.isEmpty()) "Older map parts make room for new ones"
            else "Older map parts make room for new ones, but saved areas stay",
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
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = vm::openOfflineDownload)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val stack = fontScale >= 1.45f || maxWidth < 300.dp
        val detailText = if (regions.isEmpty()) "Save the current view for offline use"
        else "${regions.size} saved offline ${if (regions.size == 1) "area" else "areas"}"
        if (stack) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Download visible map area", style = MaterialTheme.typography.bodyLarge)
                Text(
                    detailText,
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Download",
                    Modifier.align(Alignment.End).padding(top = 2.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Download visible map area", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        detailText,
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "Download",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    if (regions.isNotEmpty()) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        regions.forEachIndexed { index, region ->
            if (index > 0) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            val dateText = Format.backupDate(region.savedAt)
            val updating = vm.updatingRegion == region.id
            val detailParts = buildList {
                if (region.missing > 0) add("Parts missing")
                add(OfflineMapCache.offlineLayerLabel(region.layer))
                add(region.detail.label)
                add(Format.bytes(region.bytes))
                if (dateText != null) add(dateText)
            }
            ListRow(
                icon = Icons.Rounded.Map,
                title = region.name,
                detail = if (updating) "Downloading · ${((vm.offlineDownload?.fraction ?: 0f) * 100f).toInt()}%" else detailParts.joinToString(" · "),
                onClick = { vm.focusOfflineRegion(region) },
                tint = if (region.missing > 0) MaterialTheme.extra.paused else MaterialTheme.colorScheme.primary,
                clickLabel = "Show ${region.name} on map",
                detailLines = 2,
                trailing = {
                    if (updating) {
                        PlainIconButton(Icons.Rounded.Close, "Cancel download", vm::cancelOfflineDownload)
                    } else {
                        RowMenu(region.name) { close ->
                            MenuItem(
                                if (region.missing > 0) "Download missing parts" else "Update",
                                if (region.missing > 0) Icons.Rounded.CloudDownload else Icons.Rounded.Refresh,
                                enabled = vm.offlineDownload == null && vm.updatingRegion == null,
                            ) { close(); vm.updateOfflineRegion(region) }
                            MenuItem("Remove", Icons.Rounded.DeleteOutline) { close(); vm.deleteOfflineRegion(region.id) }
                        }
                    }
                },
            )
        }
    }
}
