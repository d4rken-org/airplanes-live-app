package eu.darken.apl.common.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Stars
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import eu.darken.apl.R

/**
 * Marks a Pro feature. Not a tap target of its own: the row or button around it opens the upgrade.
 *
 * A tonal chip with star and label, both sized with the text. From [STAR_ONLY_FONT_SCALE] on only the star
 * is left, so it fits beside a title. TalkBack reads [upgradeChipDescription] in both forms.
 */
@Composable
fun UpgradeChip(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.upgrade_chip_label)
    val description = upgradeChipDescription()
    val density = LocalDensity.current
    // As text, so it is read in place: after the title, before the description
    val announced = Modifier.clearAndSetSemantics { text = AnnotatedString(description) }

    if (density.fontScale >= STAR_ONLY_FONT_SCALE) {
        Icon(
            imageVector = Icons.TwoTone.Stars,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = modifier
                .then(announced)
                .size(with(density) { 18.sp.toDp() }),
        )
        return
    }

    Row(
        modifier = modifier
            .then(announced)
            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
            .padding(
                start = with(density) { 3.sp.toDp() },
                end = with(density) { 7.sp.toDp() },
                top = with(density) { 2.sp.toDp() },
                bottom = with(density) { 2.sp.toDp() },
            ),
        horizontalArrangement = Arrangement.spacedBy(with(density) { 3.sp.toDp() }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.TwoTone.Stars,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(with(density) { 14.sp.toDp() }),
        )
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/** "Requires upgrade, PRO" */
@Composable
fun upgradeChipDescription(): String =
    "${stringResource(R.string.upgrade_required_label)}, ${stringResource(R.string.upgrade_chip_label)}"

internal const val STAR_ONLY_FONT_SCALE = 1.5f
