package eu.darken.apl.common.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.darken.apl.R
import eu.darken.apl.main.core.aircraft.SquawkMeanings

/** Without a [term] the paragraphs show without a heading, for a dialog whose title already is the term. */
@Immutable
data class TermExplanation(val term: String?, val paragraphs: List<String>)

@Composable
fun TermExplanationDialog(
    title: String,
    entries: List<TermExplanation>,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                entries.forEach { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        entry.term?.let { Text(text = it, style = MaterialTheme.typography.titleSmall) }
                        entry.paragraphs.forEach { Text(it) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close_action)) }
        },
    )
}

@Composable
internal fun squawkExplanationLines(code: String): List<String> {
    val meanings = SquawkMeanings.of(code)
    if (meanings.isEmpty()) {
        return listOf(
            stringResource(
                R.string.map_aircraft_details_explanation_line_x_y,
                code,
                stringResource(R.string.aircraft_squawk_meaning_unknown),
            ),
        )
    }
    val separator = stringResource(R.string.common_list_separator)
    return meanings.map { meaning ->
        val text = stringResource(meaning.textRes)
        if (meaning.regions.isEmpty()) {
            stringResource(R.string.map_aircraft_details_explanation_line_x_y, code, text)
        } else {
            stringResource(
                R.string.map_aircraft_details_explanation_regional_line_x_y_z,
                code,
                meaning.regions.map { stringResource(it.labelRes) }.joinToString(separator),
                text,
            )
        }
    }
}

@Composable
internal fun worldwideSquawkLines(): List<String> = SquawkMeanings.worldwide().map { meaning ->
    stringResource(R.string.map_aircraft_details_explanation_line_x_y, meaning.code, stringResource(meaning.textRes))
}
