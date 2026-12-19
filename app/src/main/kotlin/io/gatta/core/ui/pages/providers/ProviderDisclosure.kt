package io.gatta.core.ui.pages.providers

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import io.gatta.core.ui.components.InstrumentMotion
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.gatta.core.R
import io.gatta.core.ui.components.GattaPreference
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ProviderDisclosure(title: String, summary: String?, expanded: Boolean, onClick: () -> Unit) {
    val rotation by animateFloatAsState(
        if (expanded) 180f else 0f,
        animationSpec = tween(200, easing = InstrumentMotion.Emphasized),
        label = "provider-disclosure",
    )
    val state = stringResource(if (expanded) R.string.nav_expanded else R.string.nav_collapsed)
    GattaPreference(
        title = title,
        summary = summary,
        modifier = Modifier.semantics { stateDescription = state },
        endActions = {
            Icon(Icons.Rounded.KeyboardArrowDown, null, modifier = Modifier.size(20.dp).rotate(rotation), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        },
        onClick = onClick,
    )
}
