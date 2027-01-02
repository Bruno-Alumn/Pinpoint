package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.data.LibraryFilter
import io.github.brunoalumn.pinpoint.data.Place
import io.github.brunoalumn.pinpoint.ui.theme.tabular
import io.github.brunoalumn.pinpoint.ui.theme.tabularLtr
import java.util.Locale

private const val MAX_NAME_LENGTH = 80

/** Edits a name and, when [at] is given, the coordinates that go with it. */
@Composable
fun NameDialog(title: String, name: String, onDismiss: () -> Unit, at: LatLng? = null, onSave: (String, LatLng?) -> Unit) {
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(name, TextRange(0, name.length))) }
    var coordinates by rememberSaveable { mutableStateOf(at?.let { Format.coordinates(it) }.orEmpty()) }
    // Untouched text keeps the full precision that the field rounds away.
    val parsed = if (at != null && coordinates == Format.coordinates(at)) at else CoordinateParser.parse(coordinates)?.latLng
    val valid = text.text.isNotBlank() && (at == null || parsed != null)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val save = {
        if (valid) {
            onSave(text.text.trim().take(MAX_NAME_LENGTH), parsed)
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PinpointTextField(
                    value = text,
                    onValueChange = { if (it.text.length <= MAX_NAME_LENGTH || it.text.length < text.text.length) text = it },
                    label = "Name",
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions { save() },
                )
                if (at != null) {
                    PinpointTextField(
                        value = coordinates,
                        onValueChange = { coordinates = it },
                        label = "Coordinates",
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        textStyle = MaterialTheme.typography.bodyLarge.tabularLtr,
                        isError = parsed == null,
                        supportingText = if (parsed == null) "Use latitude, longitude" else null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions { save() },
                    )
                }
            }
        },
        confirmButton = { AccentTextButton("Save", save, valid) },
        dismissButton = { AccentTextButton("Cancel", onDismiss) },
    )
}

/** Edits a favorite's name, coordinates, and optional tags with one-tap presets and custom entry. */
@Composable
fun FavoriteDialog(
    place: Place,
    suggestedTags: List<String>,
    onDismiss: () -> Unit,
    onSave: (name: String, at: LatLng, tags: List<String>) -> Unit,
) {
    var name by rememberSaveable(place.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(place.name, TextRange(0, place.name.length)))
    }
    // If reverse geocoding resolves the placeholder name before the user edits it, pick up the real name.
    LaunchedEffect(place.name) {
        if (name.text == UNNAMED && place.name != UNNAMED) {
            name = TextFieldValue(place.name, TextRange(0, place.name.length))
        }
    }
    var coordinates by rememberSaveable(place.id) { mutableStateOf(Format.coordinates(place.at)) }
    var tags by rememberSaveable(
        place.id,
        stateSaver = listSaver(save = { it }, restore = { it }),
    ) { mutableStateOf(place.tags) }
    var tagInput by rememberSaveable(place.id) { mutableStateOf("") }

    // Untouched text keeps the full precision that the field rounds away.
    val parsed = if (coordinates == Format.coordinates(place.at)) place.at else CoordinateParser.parse(coordinates)?.latLng
    val valid = name.text.isNotBlank() && parsed != null
    val canAddMore = tags.size < LibraryFilter.MAX_TAGS_PER_PLACE

    val commitTagInput: () -> Unit = {
        val added = LibraryFilter.parseTagInput(tagInput)
        if (added.isNotEmpty()) tags = LibraryFilter.normalizeTags(tags + added)
        tagInput = ""
    }
    val save = {
        if (name.text.isNotBlank() && parsed != null) {
            val added = LibraryFilter.parseTagInput(tagInput)
            val finalTags = if (added.isNotEmpty()) LibraryFilter.normalizeTags(tags + added) else tags
            tags = finalTags
            tagInput = ""
            onSave(name.text.trim().take(MAX_NAME_LENGTH), parsed, finalTags)
            onDismiss()
        }
    }

    val quickSuggestions = remember(suggestedTags, tags) {
        val currentKeys = tags.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        suggestedTags.filterNot { it.lowercase(Locale.ROOT) in currentKeys }.take(8)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text("Edit favorite", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PinpointTextField(
                    value = name,
                    onValueChange = { if (it.text.length <= MAX_NAME_LENGTH || it.text.length < name.text.length) name = it },
                    label = "Name",
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                )
                PinpointTextField(
                    value = coordinates,
                    onValueChange = { coordinates = it },
                    label = "Coordinates",
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.tabularLtr,
                    isError = parsed == null,
                    supportingText = if (parsed == null) "Use latitude, longitude" else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Tags", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "${tags.size}/${LibraryFilter.MAX_TAGS_PER_PLACE}",
                        style = MaterialTheme.typography.labelSmall.tabular,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (tags.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (tag in tags) {
                            SelectedTagChip(tag) { tags = tags.filterNot { it == tag } }
                        }
                    }
                }
                if (canAddMore) {
                    val stackTagAdd = LocalDensity.current.fontScale >= 1.5f
                    val onTagInputChange: (String) -> Unit = { next ->
                        if (next.contains(',')) {
                            val parts = next.split(',')
                            val committed = LibraryFilter.normalizeTags(tags + parts.dropLast(1))
                            tags = committed
                            tagInput = parts.last().trimStart()
                        } else {
                            tagInput = next.take(LibraryFilter.MAX_TAG_LENGTH)
                        }
                    }
                    val canCommitTag = LibraryFilter.normalizeTag(tagInput) != null
                    if (stackTagAdd) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PinpointTextField(
                                value = tagInput,
                                onValueChange = onTagInputChange,
                                label = "Add tag",
                                modifier = Modifier.fillMaxWidth(),
                                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions { commitTagInput() },
                            )
                            SecondaryButton(
                                text = "Add tag",
                                onClick = { commitTagInput() },
                                modifier = Modifier.fillMaxWidth(),
                                icon = Icons.Rounded.Add,
                                enabled = canCommitTag,
                                maxLines = 2,
                            )
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PinpointTextField(
                                value = tagInput,
                                onValueChange = onTagInputChange,
                                label = "Add tag",
                                modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions { commitTagInput() },
                            )
                            TonalIconButton(
                                icon = Icons.Rounded.Add,
                                label = "Add tag",
                                onClick = { commitTagInput() },
                                modifier = Modifier.padding(top = 6.dp),
                                enabled = canCommitTag,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (quickSuggestions.isNotEmpty()) {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (suggestion in quickSuggestions) {
                                SuggestedTagChip(suggestion) {
                                    tags = LibraryFilter.normalizeTags(tags + suggestion)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { AccentTextButton("Save", save, valid) },
        dismissButton = { AccentTextButton("Cancel", onDismiss) },
    )
}

@Composable
private fun SelectedTagChip(tag: String, onRemove: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Remove tag $tag", onClick = onRemove)
            .padding(start = 11.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            tag,
            Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(Icons.Rounded.Close, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun SuggestedTagChip(tag: String, onAdd: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Add tag $tag", onClick = onAdd)
            .padding(start = 8.dp, end = 11.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(Icons.Rounded.Add, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            tag,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
