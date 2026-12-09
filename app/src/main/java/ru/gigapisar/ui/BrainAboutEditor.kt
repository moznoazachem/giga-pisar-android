package ru.gigapisar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.gigapisar.R
import ru.gigapisar.brain.Brain
import ru.gigapisar.brain.BrainRefine
import ru.gigapisar.settings.SettingsRepository

/**
 * A few lines the person writes about themselves: their trade, their words, the names around
 * them. The Brain reads it with every take, so a word with several meanings is understood
 * and translated the way it is meant.
 */
@Composable
internal fun BrainAboutEditor(
    about: String?,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf(about.orEmpty()) }
    // "Is this what you meant?": the Brain's tidy version of the text, offered before saving.
    var proposal by rememberSaveable { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    // Saved as is once the person has seen the Brain's version and edited it.
    var reviewed by rememberSaveable { mutableStateOf(false) }
    fun saveAndClose(value: String) {
        scope.launch {
            SettingsRepository.setBrainAbout(context, value)
            onClose()
        }
    }
    // What is dictated into this page goes in as spoken: the Brain would shorten or translate it.
    // Only while the page is in front: left open in the background, it must not hold the Brain off.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> Brain.plainTakes = true
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> Brain.plainTakes = false
                    else -> Unit
                }
            }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            Brain.plainTakes = false
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(stringResource(R.string.brain_about), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        ) {
            Text(
                stringResource(R.string.brain_about_text),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Text(
                stringResource(R.string.brain_about_why),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it.take(SettingsRepository.BRAIN_ABOUT_MAX)
                    proposal = null
                },
                textStyle = MaterialTheme.typography.bodyMedium,
                minLines = 7,
                shape = RoundedCornerShape(26.dp),
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = Color.Transparent,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
            proposal?.let { offered ->
                MeantCard(
                    proposal = offered,
                    onAccept = { proposal = null; saveAndClose(offered.take(SettingsRepository.BRAIN_ABOUT_MAX)) },
                    onEdit = {
                        text = offered.take(SettingsRepository.BRAIN_ABOUT_MAX)
                        reviewed = true
                        proposal = null
                    },
                    onKeep = { proposal = null; saveAndClose(text) },
                )
            }
            // The example stands apart from the field: inside it, it looked like text ready to be saved.
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.brain_about_example_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.brain_about_example),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                stringResource(R.string.brain_about_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            TextButton(onClick = { text = "" }, enabled = text.isNotEmpty()) {
                Text(stringResource(R.string.brain_about_clear))
            }
            Button(
                onClick = {
                    if (reviewed || text.isBlank()) {
                        saveAndClose(text)
                        return@Button
                    }
                    checking = true
                    scope.launch {
                        val answer =
                            try {
                                BrainRefine.refine(context, text, BrainRefine.Kind.ABOUT) ?: text
                            } catch (_: Exception) {
                                android.widget.Toast.makeText(context, context.getString(R.string.brain_meant_failed), android.widget.Toast.LENGTH_LONG).show()
                                null
                            }
                        checking = false
                        when {
                            answer == null -> saveAndClose(text)
                            answer.trim() == text.trim() -> saveAndClose(text)
                            else -> proposal = answer
                        }
                    }
                },
                enabled = !checking && text.trim() != about.orEmpty().trim(),
            ) {
                Text(stringResource(if (checking) R.string.brain_meant_checking else R.string.brain_prompt_save))
            }
        }
    }
}
