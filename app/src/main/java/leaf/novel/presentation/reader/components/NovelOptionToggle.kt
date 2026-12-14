package leaf.novel.presentation.reader.components

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha

/**
 * A matching option as a short symbol, the way a code editor's find bar shows them, so the search
 * and the replacement rules can carry their options without a row of chips each. [description]
 * names it for accessibility.
 */
@Composable
internal fun NovelOptionToggle(
    symbol: String,
    description: StringResource,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val name = stringResource(description)
    val colors = MaterialTheme.colorScheme
    val on = checked && enabled
    Surface(
        checked = on,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = if (on) colors.secondaryContainer else colors.surfaceContainerHighest,
        contentColor = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant,
        modifier = Modifier.semantics { contentDescription = name },
    ) {
        Text(
            text = symbol,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .then(if (enabled) Modifier else Modifier.secondaryItemAlpha()),
        )
    }
}
