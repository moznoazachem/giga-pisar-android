package ru.gigapisar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.gigapisar.R
import ru.gigapisar.brain.BrainRefine
import ru.gigapisar.settings.SettingsRepository

/** The Brain's instruction for a button of the column, opened from its row: null for none. */
internal object PromptEditing {
    var kind by mutableStateOf<ru.gigapisar.brain.Brain.Kind?>(null)
}

/** Which volume key's own action is open: true for volume down, false for up, null for none. */
/** Whose "your own action" is being written. */
internal enum class ActionOf { LOWER, UPPER, FAB }

internal object KeyActionEditing {
    var of by mutableStateOf<ActionOf?>(null)
}

/** Which button of one's own is open in its editor: -1 for a new one, null for none. */
internal object CustomChoiceEditing {
    var index by mutableStateOf<Int?>(null)
}

/**
 * A button of one's own, on a page of its own like "Context": its name in the column and what
 * the Brain is to do with the text. On saving the Brain offers its clearer wording.
 */
@Composable
internal fun CustomChoiceEditor(
    index: Int,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val loaded by SettingsRepository.takeChoices(context).collectAsState(initial = null)
    val choices = loaded ?: return
    val initial = choices.custom.getOrNull(index)
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var instruction by rememberSaveable { mutableStateOf(initial?.instruction ?: "") }
    var proposal by rememberSaveable { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    // Saved as is once the person has seen the Brain's wording and edited it.
    var reviewed by rememberSaveable { mutableStateOf(false) }

    fun save(value: String) {
        // A name cleared while the Brain's wording was on the screen: a button without one would be dropped.
        val named = name.trim().ifEmpty { initial?.name ?: return }
        val next = SettingsRepository.CustomChoice(named, value.trim().take(SettingsRepository.CUSTOM_CHOICE_INSTRUCTION_MAX), initial?.enabled ?: true)
        val list = choices.custom.toMutableList()
        if (index in list.indices) list[index] = next else list += next
        scope.launch {
            SettingsRepository.setTakeChoices(context, choices.copy(custom = list))
            onClose()
        }
    }

    val fieldColors =
        OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedBorderColor = Color.Transparent,
        )

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(stringResource(R.string.take_custom_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        ) {
            Text(
                stringResource(R.string.take_custom_page_text),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Text(
                stringResource(R.string.take_custom_name),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp),
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.replace('\n', ' ').take(SettingsRepository.CUSTOM_CHOICE_NAME_MAX) },
                placeholder = { Text(stringResource(R.string.take_custom_name_example)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge,
                shape = RoundedCornerShape(26.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.take_custom_instruction),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp),
            )
            OutlinedTextField(
                value = instruction,
                onValueChange = {
                    instruction = it.take(SettingsRepository.CUSTOM_CHOICE_INSTRUCTION_MAX)
                    proposal = null
                },
                placeholder = { Text(stringResource(R.string.take_custom_instruction_example)) },
                minLines = 5,
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(26.dp),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            val offered = proposal
            if (offered != null) {
                MeantCard(
                    proposal = offered,
                    onAccept = { save(offered) },
                    onEdit = {
                        instruction = offered.take(SettingsRepository.CUSTOM_CHOICE_INSTRUCTION_MAX)
                        reviewed = true
                        proposal = null
                    },
                    onKeep = { save(instruction) },
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(26.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.take_custom_examples_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(R.string.take_custom_examples),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (proposal == null) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                if (initial != null) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                SettingsRepository.setTakeChoices(context, choices.copy(custom = choices.custom.filterIndexed { i, _ -> i != index }))
                                onClose()
                            }
                        },
                    ) { Text(stringResource(R.string.take_custom_delete), color = MaterialTheme.colorScheme.error) }
                } else {
                    Spacer(modifier = Modifier.padding(1.dp))
                }
                Button(
                    enabled = !checking && name.isNotBlank() && instruction.isNotBlank(),
                    onClick = {
                        keyboard?.hide()
                        // Unchanged or already seen in the Brain's words: saved as it is.
                        if (reviewed || instruction.trim() == initial?.instruction) {
                            save(instruction)
                            return@Button
                        }
                        checking = true
                        scope.launch {
                            val answer =
                                try {
                                    BrainRefine.refine(context, instruction, BrainRefine.Kind.BUTTON)
                                } catch (_: Exception) {
                                    android.widget.Toast.makeText(context, context.getString(R.string.brain_meant_failed), android.widget.Toast.LENGTH_LONG).show()
                                    null
                                }
                            checking = false
                            if (answer == null || answer.trim() == instruction.trim()) save(instruction) else proposal = answer
                        }
                    },
                ) {
                    Text(stringResource(if (checking) R.string.brain_meant_checking else R.string.take_custom_save))
                }
            }
        }
    }
}

/**
 * "Your own action" of a volume key, on a page like "Context": what the Brain does with the
 * text. On saving the Brain offers its clearer wording, and the key is set to do it.
 */
@Composable
internal fun KeyActionEditor(
    of: ActionOf,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val loaded by SettingsRepository.brain(context).collectAsState(initial = null)
    val brain = loaded ?: return
    val initial =
        when (of) {
            ActionOf.LOWER -> brain.lowerAction
            ActionOf.UPPER -> brain.upperAction
            ActionOf.FAB -> brain.fabAction
        }
    var instruction by rememberSaveable { mutableStateOf(initial) }
    var proposal by rememberSaveable { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var reviewed by rememberSaveable { mutableStateOf(false) }

    fun save(value: String) {
        scope.launch {
            val action = value.trim().take(SettingsRepository.CUSTOM_CHOICE_INSTRUCTION_MAX)
            if (of == ActionOf.FAB) {
                SettingsRepository.setFabAction(context, action)
            } else {
                SettingsRepository.setKeyAction(context, of == ActionOf.LOWER, action)
            }
            onClose()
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
            Text(stringResource(R.string.key_action), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        ) {
            Text(
                stringResource(
                    when (of) {
                        ActionOf.LOWER -> R.string.key_action_page_lower
                        ActionOf.UPPER -> R.string.key_action_page_upper
                        ActionOf.FAB -> R.string.key_action_page_fab
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Text(
                stringResource(R.string.take_custom_instruction),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp),
            )
            OutlinedTextField(
                value = instruction,
                onValueChange = {
                    instruction = it.take(SettingsRepository.CUSTOM_CHOICE_INSTRUCTION_MAX)
                    proposal = null
                },
                placeholder = { Text(stringResource(R.string.take_custom_instruction_example)) },
                minLines = 5,
                textStyle = MaterialTheme.typography.bodyMedium,
                shape = RoundedCornerShape(26.dp),
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = Color.Transparent,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
            val offered = proposal
            if (offered != null) {
                MeantCard(
                    proposal = offered,
                    onAccept = { save(offered) },
                    onEdit = {
                        instruction = offered.take(SettingsRepository.CUSTOM_CHOICE_INSTRUCTION_MAX)
                        reviewed = true
                        proposal = null
                    },
                    onKeep = { save(instruction) },
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(26.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.take_custom_examples_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(R.string.key_action_examples),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (proposal == null) {
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Button(
                    enabled = !checking && instruction.isNotBlank(),
                    onClick = {
                        keyboard?.hide()
                        if (reviewed || instruction.trim() == initial.trim()) {
                            save(instruction)
                            return@Button
                        }
                        checking = true
                        scope.launch {
                            val answer =
                                try {
                                    BrainRefine.refine(context, instruction, BrainRefine.Kind.BUTTON)
                                } catch (_: Exception) {
                                    android.widget.Toast.makeText(context, context.getString(R.string.brain_meant_failed), android.widget.Toast.LENGTH_LONG).show()
                                    null
                                }
                            checking = false
                            if (answer == null || answer.trim() == instruction.trim()) save(instruction) else proposal = answer
                        }
                    },
                ) {
                    Text(stringResource(if (checking) R.string.brain_meant_checking else R.string.take_custom_save))
                }
            }
        }
    }
}
