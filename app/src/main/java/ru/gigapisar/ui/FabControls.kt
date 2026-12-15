package ru.gigapisar.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.gigapisar.R
import ru.gigapisar.overlay.FabPreview
import ru.gigapisar.settings.SettingsRepository

/**
 * Size slider for the floating button. Smooth, no steps; the original size sits in the middle.
 * While it moves, the real button shows over the screen at that size (see [FabPreview]).
 */
@Composable
internal fun FabSizeRow(
    scale: Float,
    onScale: (Float) -> Unit,
) = FabSliderRow(
    title = R.string.fab_size,
    low = R.string.fab_size_smaller,
    high = R.string.fab_size_bigger,
    current = scale,
    range = SettingsRepository.FAB_SCALE_MIN..SettingsRepository.FAB_SCALE_MAX,
    preview = FabPreview.scale,
    onSet = onScale,
)

/** Size of the buttons after a dictation; a sample of them shows while the slider moves. */
@Composable
internal fun ChoicesSizeRow(
    scale: Float,
    onScale: (Float) -> Unit,
) = FabSliderRow(
    title = R.string.take_choices_size,
    low = R.string.fab_size_smaller,
    high = R.string.fab_size_bigger,
    current = scale,
    range = SettingsRepository.CHOICES_SCALE_MIN..SettingsRepository.CHOICES_SCALE_MAX,
    preview = FabPreview.choicesScale,
    onSet = onScale,
)

/** How dense the clear glass of the button is; the real button shows it while the slider moves. */
@Composable
internal fun FabOpacityRow(
    opacity: Float,
    onOpacity: (Float) -> Unit,
) = FabSliderRow(
    title = R.string.fab_opacity,
    low = R.string.fab_opacity_clear,
    high = R.string.fab_opacity_dense,
    current = opacity,
    range = 0f..SettingsRepository.FAB_OPACITY_MAX,
    preview = FabPreview.opacity,
    onSet = onOpacity,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FabSliderRow(
    title: Int,
    low: Int,
    high: Int,
    current: Float,
    range: ClosedFloatingPointRange<Float>,
    preview: kotlinx.coroutines.flow.MutableStateFlow<Float?>,
    onSet: (Float) -> Unit,
) {
    var value by remember { mutableFloatStateOf(current) }
    LaunchedEffect(current) { value = current }
    Column(modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 10.dp)) {
        Text(stringResource(title), fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
        Slider(
            value = value,
            onValueChange = {
                value = it
                preview.value = it
            },
            onValueChangeFinished = {
                onSet(value)
                preview.value = null
            },
            valueRange = range,
            // A thin track and a round thumb, as in the phone's own settings.
            thumb = {
                Box(modifier = Modifier.size(18.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            },
            track = { state ->
                val span = state.valueRange.endInclusive - state.valueRange.start
                val filled = if (span > 0f) ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f) else 0f
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth(filled)
                                .height(6.dp)
                                .background(MaterialTheme.colorScheme.primary),
                    )
                }
            },
        )
        Row {
            Text(
                stringResource(low),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(modifier = Modifier.weight(1f))
            Text(
                stringResource(high),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Hide in apps": which apps, opening the list. */
@Composable
internal fun FabHiddenAppsRow(
    names: List<String>,
    onOpen: () -> Unit,
) {
    val summary =
        when {
            names.isEmpty() -> stringResource(R.string.fab_hidden_none)
            names.size <= 2 -> names.joinToString(", ")
            else -> stringResource(R.string.fab_hidden_more, names.take(2).joinToString(", "), names.size - 2)
        }
    OneRow(
        title = stringResource(R.string.fab_hidden_apps),
        subtitle = summary,
        subtitleColor = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable(onClick = onOpen),
        trailing = { OneChevron() },
    )
}

/**
 * While the floating button's settings page is on screen (and the app is in front), the real
 * button stays out over it, to be moved about and tried at its size and glass.
 */
@Composable
internal fun FabPageSample() {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> FabPreview.onPage.value = true
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> FabPreview.onPage.value = false
                    else -> Unit
                }
            }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            FabPreview.onPage.value = false
        }
    }
}
