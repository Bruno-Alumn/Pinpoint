package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.data.BackupDocument
import io.github.brunoalumn.pinpoint.data.BackupMode
import io.github.brunoalumn.pinpoint.data.BackupSelection
import io.github.brunoalumn.pinpoint.data.Library
import io.github.brunoalumn.pinpoint.data.PinpointBackup
import io.github.brunoalumn.pinpoint.data.Settings
import io.github.brunoalumn.pinpoint.ui.theme.extra
import io.github.brunoalumn.pinpoint.ui.theme.tabular

/** Returns a concise warning banner message when a partially corrupted backup had entries skipped. */
internal fun backupSkippedWarning(document: BackupDocument): String? {
    if (!document.hasSkippedData) return null
    val summary = document.skippedSummary()
    return if (!summary.isNullOrBlank()) {
        "$summary. The rest can still be restored."
    } else {
        "Some damaged entries were skipped. The rest can still be restored."
    }
}

private val SelectionSaver = listSaver<BackupSelection, Boolean>(
    save = { listOf(it.favorites, it.routes, it.routines, it.settings) },
    restore = { (favorites, routes, routines, settings) -> BackupSelection(favorites, routes, routines, settings) },
)

/** Lets the user choose which categories to include when exporting a Pinpoint JSON backup. */
@Composable
fun ExportBackupDialog(
    library: Library,
    onDismiss: () -> Unit,
    onExport: (BackupSelection) -> Unit,
) {
    var selection by rememberSaveable(library, stateSaver = SelectionSaver) { mutableStateOf(PinpointBackup.defaultExportSelection(library)) }
    val canExport = selection.hasAnyFor(library)

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text("Export backup", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Choose what to include in your backup file.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column {
                    BackupCategoryRow(
                        icon = Icons.Rounded.Star,
                        title = "Favorites",
                        detail = if (library.favorites.isEmpty()) "None saved" else countLabel(library.favorites.size, "place"),
                        checked = selection.favorites && library.favorites.isNotEmpty(),
                        enabled = library.favorites.isNotEmpty(),
                        onToggle = { selection = selection.copy(favorites = it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupCategoryRow(
                        icon = Icons.Rounded.Route,
                        title = "Saved routes",
                        detail = if (library.routes.isEmpty()) "None saved" else countLabel(library.routes.size, "route"),
                        checked = selection.routes && library.routes.isNotEmpty(),
                        enabled = library.routes.isNotEmpty(),
                        onToggle = { selection = selection.copy(routes = it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupCategoryRow(
                        icon = Icons.Rounded.EventRepeat,
                        title = "Routines",
                        detail = if (library.routines.isEmpty()) "None saved" else countLabel(library.routines.size, "routine"),
                        checked = selection.routines && library.routines.isNotEmpty(),
                        enabled = library.routines.isNotEmpty(),
                        onToggle = { selection = selection.copy(routines = it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupCategoryRow(
                        icon = Icons.Rounded.Tune,
                        title = "Settings",
                        detail = "Theme, units, accuracy, linger and joystick",
                        checked = selection.settings,
                        enabled = true,
                        onToggle = { selection = selection.copy(settings = it) },
                    )
                }
            }
        },
        confirmButton = {
            AccentTextButton(
                "Save backup",
                onClick = {
                    if (canExport) {
                        onDismiss()
                        onExport(selection)
                    }
                },
                enabled = canExport,
            )
        },
        dismissButton = { AccentTextButton("Cancel", onDismiss) },
    )
}

/** Previews a parsed backup file, lets the user pick Merge or Replace and categories, and confirms restore. */
@Composable
fun RestoreBackupDialog(
    document: BackupDocument,
    currentLibrary: Library,
    currentSettings: Settings,
    onDismiss: () -> Unit,
    onRestore: (BackupSelection, BackupMode) -> Unit,
) {
    var selection by rememberSaveable(document.exportedAt, stateSaver = SelectionSaver) { mutableStateOf(PinpointBackup.defaultSelection(document)) }
    var mode by rememberSaveable(document.exportedAt) { mutableStateOf(BackupMode.MERGE) }
    val plan = remember(currentLibrary, currentSettings, document, selection, mode) {
        PinpointBackup.plan(currentLibrary, currentSettings, document, selection, mode)
    }
    val canRestore = selection.hasAnyFor(document)
    val metadata = remember(document) {
        listOfNotNull(
            document.appVersion.takeIf { it.isNotBlank() }?.let { "Pinpoint $it" },
            Format.backupDate(document.exportedAt),
        ).joinToString(" · ")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = {
            Column {
                Text("Restore backup", style = MaterialTheme.typography.titleLarge)
                if (metadata.isNotEmpty()) {
                    Text(
                        metadata,
                        Modifier.padding(top = 2.dp),
                        style = MaterialTheme.typography.bodySmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val skippedWarning = remember(document) { backupSkippedWarning(document) }
                if (skippedWarning != null) {
                    val extra = MaterialTheme.extra
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = extra.pausedContainer,
                        contentColor = extra.onPausedContainer,
                        border = BorderStroke(1.dp, extra.paused.copy(alpha = 0.35f)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.WarningAmber, null, Modifier.size(18.dp), tint = extra.paused)
                            Text(
                                text = skippedWarning,
                                style = MaterialTheme.typography.bodySmall,
                                color = extra.onPausedContainer,
                            )
                        }
                    }
                }
                Segmented(
                    options = listOf(BackupMode.MERGE to "Merge", BackupMode.REPLACE to "Replace"),
                    selected = mode,
                    onSelect = { mode = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (mode == BackupMode.MERGE) {
                        "Adds missing items and combines tags without deleting your current library."
                    } else {
                        "Replaces each selected category with this backup. You can undo right after."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column {
                    BackupCategoryRow(
                        icon = Icons.Rounded.Star,
                        title = "Favorites",
                        detail = if (document.favorites.isEmpty()) "Not in backup" else countLabel(document.favorites.size, "place"),
                        checked = selection.favorites && document.favorites.isNotEmpty(),
                        enabled = document.favorites.isNotEmpty(),
                        onToggle = { selection = selection.copy(favorites = it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupCategoryRow(
                        icon = Icons.Rounded.Route,
                        title = "Saved routes",
                        detail = if (document.routes.isEmpty()) "Not in backup" else countLabel(document.routes.size, "route"),
                        checked = selection.routes && document.routes.isNotEmpty(),
                        enabled = document.routes.isNotEmpty(),
                        onToggle = { selection = selection.copy(routes = it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupCategoryRow(
                        icon = Icons.Rounded.EventRepeat,
                        title = "Routines",
                        detail = if (document.routines.isEmpty()) "Not in backup" else countLabel(document.routines.size, "routine"),
                        checked = selection.routines && document.routines.isNotEmpty(),
                        enabled = document.routines.isNotEmpty(),
                        onToggle = { selection = selection.copy(routines = it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupCategoryRow(
                        icon = Icons.Rounded.Tune,
                        title = "Settings",
                        detail = if (document.settings == null) "Not in backup" else "Theme, units, accuracy, linger and joystick",
                        checked = selection.settings && document.settings != null,
                        enabled = document.settings != null,
                        onToggle = { selection = selection.copy(settings = it) },
                    )
                }
                Text(
                    text = if (canRestore) plan.previewSummary() else "Select at least one item to restore",
                    modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge.tabular,
                    color = if (canRestore && plan.hasChanges) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        },
        confirmButton = {
            AccentTextButton(
                "Restore",
                onClick = { if (canRestore) onRestore(selection, mode) },
                enabled = canRestore,
            )
        },
        dismissButton = { AccentTextButton("Cancel", onDismiss) },
    )
}

@Composable
private fun BackupCategoryRow(
    icon: ImageVector,
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onToggle,
            )
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = colors.onSurfaceVariant,
        )
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall.tabular,
                color = colors.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = if (checked) colors.primary else colors.onSurfaceVariant,
        )
    }
}

private fun countLabel(count: Int, singular: String): String =
    if (count == 1) "1 $singular" else "$count ${singular}s"
