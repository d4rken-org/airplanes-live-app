package eu.darken.apl.feeder.ui.actions

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import eu.darken.apl.R
import eu.darken.apl.common.settings.SettingsSwitchItem
import eu.darken.apl.feeder.core.server.FeederProblemCategory

@Composable
fun FeederProblemNotificationsSection(
    categories: Set<FeederProblemCategory>,
    onToggle: (FeederProblemCategory, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        FeederProblemCategory.entries.forEach { category ->
            val checked = category in categories
            SettingsSwitchItem(
                title = stringResource(category.titleRes),
                summary = stringResource(category.summaryRes),
                checked = checked,
                onCheckedChange = { onToggle(category, it) },
            )
        }
    }
}

@get:StringRes
private val FeederProblemCategory.titleRes: Int
    get() = when (this) {
        FeederProblemCategory.MESSAGE_RATE -> R.string.feeder_problem_notify_message_rate_label
        FeederProblemCategory.MLAT -> R.string.feeder_problem_notify_mlat_label
        FeederProblemCategory.CONNECTION -> R.string.feeder_problem_notify_connection_label
    }

@get:StringRes
private val FeederProblemCategory.summaryRes: Int
    get() = when (this) {
        FeederProblemCategory.MESSAGE_RATE -> R.string.feeder_problem_notify_message_rate_summary
        FeederProblemCategory.MLAT -> R.string.feeder_problem_notify_mlat_summary
        FeederProblemCategory.CONNECTION -> R.string.feeder_problem_notify_connection_summary
    }
