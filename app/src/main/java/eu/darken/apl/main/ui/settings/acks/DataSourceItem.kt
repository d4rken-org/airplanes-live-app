package eu.darken.apl.main.ui.settings.acks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import eu.darken.apl.common.isWebLink
import eu.darken.apl.server.api.DataSourceDto
import kotlin.math.roundToInt

/**
 * Looks like a settings row. The licence and notice sit below the clickable part, so tapping them never opens the
 * source's [DataSourceDto.url]; only the licence link opens its own url.
 */
@Composable
fun DataSourceItem(
    source: DataSourceDto,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val licence = source.licence
    val notice = source.notice
    val hasFooter = licence != null || notice != null
    val rowClick = if (source.url.isWebLink()) {
        Modifier.clickable { onOpenUrl(source.url) }
    } else {
        Modifier
    }
    Column(modifier = modifier.fillMaxWidth()) {
        // The icon centers on the title's first line, also when the title wraps
        val firstLineCenter = remember { IntArray(1) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(rowClick)
                .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = if (hasFooter) 0.dp else 16.dp),
        ) {
            Icon(
                imageVector = Icons.TwoTone.Public,
                contentDescription = null,
                modifier = Modifier
                    .padding(end = 16.dp)
                    .size(24.dp)
                    .alignBy { it.measuredHeight / 2 },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .alignBy { firstLineCenter[0] },
            ) {
                Text(
                    text = source.name,
                    style = MaterialTheme.typography.bodyLarge.copy(hyphens = Hyphens.Auto),
                    color = MaterialTheme.colorScheme.onSurface,
                    onTextLayout = {
                        firstLineCenter[0] = ((it.getLineTop(0) + it.getLineBottom(0)) / 2).roundToInt()
                    },
                )
                Text(
                    text = source.supplies,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        if (hasFooter) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // Icon start padding, icon and its end padding: aligned with the title
                    .padding(start = 56.dp, top = 4.dp, end = 16.dp, bottom = 16.dp),
            ) {
                if (licence != null) {
                    val linkStyles = TextLinkStyles(
                        style = SpanStyle(
                            color = MaterialTheme.colorScheme.primary,
                            textDecoration = TextDecoration.Underline,
                        ),
                    )
                    val licenceUrl = licence.url
                    val text = if (licenceUrl != null && licenceUrl.isWebLink()) {
                        buildAnnotatedString {
                            withLink(
                                LinkAnnotation.Url(
                                    url = licenceUrl,
                                    styles = linkStyles,
                                    linkInteractionListener = LinkInteractionListener { onOpenUrl(licenceUrl) },
                                ),
                            ) { append(licence.name) }
                        }
                    } else {
                        AnnotatedString(licence.name)
                    }
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (notice != null) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = if (licence != null) 4.dp else 0.dp),
                    )
                }
            }
        }
    }
}
