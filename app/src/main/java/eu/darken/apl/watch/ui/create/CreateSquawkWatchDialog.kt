package eu.darken.apl.watch.ui.create

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import eu.darken.apl.R
import eu.darken.apl.common.compose.TermExplanation
import eu.darken.apl.common.compose.TermExplanationDialog
import eu.darken.apl.common.compose.worldwideSquawkLines
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.navigation.NavigationEventHandler

@Composable
fun CreateSquawkWatchDialogHost(
    squawk: String? = null,
    note: String? = null,
    vm: CreateSquawkWatchViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    val isAllowed by vm.isAllowed.collectAsState(true)

    CreateSquawkWatchDialog(
        initialSquawk = squawk ?: "",
        initialNote = note ?: "",
        isAllowed = isAllowed,
        onCreate = { input, comment -> vm.create(input, comment) },
        onDismiss = { vm.navUp() },
    )
}

@Composable
internal fun CreateSquawkWatchDialog(
    initialSquawk: String,
    initialNote: String,
    isAllowed: Boolean,
    onCreate: (squawk: String, note: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var inputValue by remember { mutableStateOf(initialSquawk) }
    var commentValue by remember { mutableStateOf(initialNote) }
    var explaining by remember { mutableStateOf(false) }
    val isValid = inputValue.length == 4 && isAllowed

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.watch_list_add_squawk_title)) },
        text = {
            Column {
                Text(stringResource(R.string.watch_list_add_squawk_msg))
                if (!isAllowed) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.watch_create_feeder_required),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = inputValue,
                    onValueChange = { inputValue = it },
                    label = { Text(stringResource(R.string.watch_list_add_watch_type_label_squawk)) },
                    trailingIcon = {
                        IconButton(onClick = { explaining = true }) {
                            Icon(
                                imageVector = Icons.TwoTone.Info,
                                contentDescription = stringResource(R.string.map_aircraft_details_explain_squawk),
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = commentValue,
                    onValueChange = { commentValue = it },
                    label = { Text(stringResource(R.string.watchlist_note_label)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onCreate(inputValue, commentValue) },
                enabled = isValid,
            ) {
                Text(stringResource(R.string.common_add_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel_action))
            }
        },
    )

    if (explaining) {
        TermExplanationDialog(
            title = stringResource(R.string.common_squawk_label),
            entries = listOf(
                TermExplanation(
                    term = null,
                    paragraphs = listOf(
                        stringResource(R.string.aircraft_squawk_explanation_intro),
                        stringResource(R.string.watch_create_squawk_explanation_worldwide),
                    ) + worldwideSquawkLines(),
                ),
            ),
            onDismiss = { explaining = false },
        )
    }
}
