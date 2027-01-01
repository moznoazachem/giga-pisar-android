package ru.gigapisar.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.gigapisar.R
import ru.gigapisar.model.ModelDownload
import ru.gigapisar.model.ModelManager

/**
 * TinyASR is not on the phone yet: the same card as for a new main model, a button and then
 * a progress bar. Once downloaded, the model shows up in the list above and the card goes.
 */
@Composable
internal fun TinyModelCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by ModelDownload.tinyState.collectAsState()
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.tiny_new_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.tiny_new_text), style = MaterialTheme.typography.bodyMedium)
            when (val s = state) {
                is ModelDownload.State.Running -> {
                    LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth().height(6.dp))
                    Text(stringResource(R.string.update_downloading, s.percent), style = MaterialTheme.typography.bodySmall)
                }
                else -> {
                    if (s is ModelDownload.State.Failed) {
                        Text(
                            stringResource(R.string.update_failed, s.reason),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(onClick = { ModelDownload.startTiny(context) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (s is ModelDownload.State.Failed) R.string.setup_model_retry else R.string.tiny_new_button))
                    }
                }
            }
        }
    }
}

/**
 * "A new speech model is out", for a phone that still dictates with GigaAM v3. One button:
 * v4 downloads while the old model keeps working, then takes over and the banner goes.
 */
@Composable
internal fun ModelBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by ModelDownload.state.collectAsState()
    val manager = remember { ModelManager(context) }
    if (state is ModelDownload.State.Done || manager.isNewInstalled()) return

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.model_new_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.model_new_text), style = MaterialTheme.typography.bodyMedium)
            when (val s = state) {
                is ModelDownload.State.Running -> {
                    LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth().height(6.dp))
                    Text(stringResource(R.string.update_downloading, s.percent), style = MaterialTheme.typography.bodySmall)
                }
                else -> {
                    if (s is ModelDownload.State.Failed) {
                        Text(
                            stringResource(R.string.update_failed, s.reason),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(onClick = { ModelDownload.start(context) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (s is ModelDownload.State.Failed) R.string.setup_model_retry else R.string.setup_model_button))
                    }
                }
            }
        }
    }
}
