package io.github.brunoalumn.pinpoint.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.pinpoint.core.CoordinateParser
import io.github.brunoalumn.pinpoint.core.LatLng
import io.github.brunoalumn.pinpoint.ui.theme.tabular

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
            onSave(text.text, parsed)
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                PinpointTextField(
                    value = text,
                    onValueChange = { text = it },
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
                        textStyle = MaterialTheme.typography.bodyLarge.tabular,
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
