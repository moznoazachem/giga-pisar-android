package ru.gigapisar.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import ru.gigapisar.BuildConfig
import ru.gigapisar.R
import ru.gigapisar.brain.Brain
import ru.gigapisar.settings.AppLanguage
import ru.gigapisar.settings.InsertionMode
import ru.gigapisar.settings.SettingsRepository
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import ru.gigapisar.model.ModelDownload
import ru.gigapisar.model.ModelManager
import ru.gigapisar.update.Updates

private const val SITE_URL = "https://gigapisar.github.io"
private const val SOURCE_URL = "https://github.com/moznoazachem/giga-pisar-android"
private const val LICENSES_URL = "$SOURCE_URL/blob/main/THIRD_PARTY.md"
private const val DOWNLOAD_URL = "https://github.com/moznoazachem/giga-pisar-android/releases/latest"

/** The settings as one list in the style of the system Settings app. */
@Composable
internal fun SettingsList(
    insertionMode: InsertionMode,
    virtualButtonVisible: Boolean,
    volumeKeyEnabled: Boolean,
    lowerSummary: String = "",
    upperSummary: String = "",
    fabSummary: String = "",
    vibrationEnabled: Boolean,
    noClipboard: Boolean = false,
    simpleSyntax: Boolean = false,
    dropHesitations: Boolean = true,
    noFinalPeriod: Boolean = false,
    fabScale: Float = 1f,
    fabOpacity: Float = SettingsRepository.FAB_OPACITY_DEFAULT,
    fabGestures: Boolean = true,
    hiddenAppNames: List<String> = emptyList(),
    microphoneGranted: Boolean,
    accessibilityEnabled: Boolean,
    onInsertionMode: (InsertionMode) -> Unit,
    onVirtualButton: (Boolean) -> Unit,
    onVolumeKey: (Boolean) -> Unit,
    onVibration: (Boolean) -> Unit,
    onNoClipboard: (Boolean) -> Unit = {},
    onSimpleSyntax: (Boolean) -> Unit = {},
    onDropHesitations: (Boolean) -> Unit = {},
    onNoFinalPeriod: (Boolean) -> Unit = {},
    onFabScale: (Float) -> Unit = {},
    onFabOpacity: (Float) -> Unit = {},
    onFabGestures: (Boolean) -> Unit = {},
    onOpenHiddenApps: () -> Unit = {},
    onRequestMicrophone: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    brainSection: @Composable () -> Unit = {},
    contextSection: @Composable () -> Unit = {},
    onLanguageChanged: () -> Unit = {},
    page: SettingsPage = SettingsPage.MAIN,
    onOpen: (SettingsPage) -> Unit = {},
) {
    val context = LocalContext.current
    val permissionsOk = microphoneGranted && accessibilityEnabled
    val permissionRows: Rows.() -> Unit = {
        row {
            StatusRow(
                title = R.string.microphone,
                ok = microphoneGranted,
                okText = R.string.permission_granted,
                badText = R.string.permission_denied,
                onClick = if (microphoneGranted) null else onRequestMicrophone,
            )
        }
        row {
            StatusRow(
                title = R.string.accessibility_service,
                ok = accessibilityEnabled,
                okText = R.string.service_enabled,
                badText = R.string.service_disabled,
                onClick = onOpenAccessibilitySettings,
                chevron = true,
            )
        }
    }
    Column {
        when (page) {
            // The short list: each row either switches a thing or opens its page.
            SettingsPage.MAIN -> {
                if (!permissionsOk) {
                    SectionTitle(R.string.section_permissions)
                    Group(build = permissionRows)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Group {
                    // Headings that open their pages: the switches are inside, one tap fewer here.
                    row {
                        val tiny = rememberTinyInUse()
                        val newModel = remember { ru.gigapisar.model.ModelManager(context) }.isNewInstalled()
                        OneRow(
                            title = stringResource(R.string.section_recognition),
                            // Empty until the setting is read, so the other model does not flash by.
                            subtitle =
                                when (tiny) {
                                    null -> ""
                                    true -> stringResource(R.string.tiny_asr)
                                    false -> stringResource(if (newModel) R.string.model_name else R.string.model_name_old)
                                },
                            modifier = Modifier.clickable { onOpen(SettingsPage.SPEECH) },
                            trailing = { OneChevron() },
                        )
                    }
                    row {
                        OneRow(
                            title = stringResource(R.string.floating_button),
                            subtitle = stringResource(if (virtualButtonVisible) R.string.settings_button_summary else R.string.settings_row_off),
                            modifier = Modifier.clickable { onOpen(SettingsPage.BUTTON) },
                            trailing = { OneChevron() },
                        )
                    }
                    row {
                        // Each key has its own switch now: with both off, recording by key is off.
                        val keysContext = LocalContext.current
                        val keys = remember(keysContext) { SettingsRepository.brain(keysContext) }.collectAsState(initial = null).value
                        val keysOn = volumeKeyEnabled && (keys == null || keys.lowerOn || keys.upperOn)
                        OneRow(
                            title = stringResource(R.string.volume_key),
                            subtitle = stringResource(if (keysOn) R.string.settings_keys_summary else R.string.settings_row_off),
                            modifier = Modifier.clickable { onOpen(SettingsPage.KEYS) },
                            trailing = { OneChevron() },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Group {
                    row {
                        OneRow(
                            title = stringResource(R.string.settings_text),
                            subtitle = stringResource(R.string.settings_text_summary),
                            modifier = Modifier.clickable { onOpen(SettingsPage.TEXT) },
                            trailing = { OneChevron() },
                        )
                    }
                    row { brainSection() }
                    row { contextSection() }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Group { switch(R.string.vibration, R.string.vibration_hint, vibrationEnabled, onVibration) }
                Spacer(modifier = Modifier.height(8.dp))
                Group {
                    row {
                        OneRow(
                            title = stringResource(R.string.section_about),
                            subtitle = stringResource(R.string.settings_about_summary),
                            modifier = Modifier.clickable { onOpen(SettingsPage.ABOUT) },
                            trailing = { OneChevron() },
                        )
                    }
                }
            }

            SettingsPage.BUTTON -> {
                FabPageSample()
                Group {
                    switch(
                        R.string.settings_enabled,
                        if (insertionMode == InsertionMode.TEXT_FIELD) {
                            R.string.floating_button_text_field
                        } else {
                            R.string.floating_button_always
                        },
                        virtualButtonVisible,
                        onVirtualButton,
                    )
                }
                if (virtualButtonVisible) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Group {
                        switch(R.string.fab_gestures, R.string.fab_gestures_hint, fabGestures, onFabGestures)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Group {
                        row { FabSizeRow(scale = fabScale, onScale = onFabScale) }
                        row { FabOpacityRow(opacity = fabOpacity, onOpacity = onFabOpacity) }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Group { row { FabHiddenAppsRow(names = hiddenAppNames, onOpen = onOpenHiddenApps) } }
                    Spacer(modifier = Modifier.height(8.dp))
                    // The button's own choice of what goes in, apart from volume down's.
                    Group {
                        row {
                            OneRow(
                                title = stringResource(R.string.take_text_title),
                                subtitle = fabSummary,
                                modifier = Modifier.clickable { onOpen(SettingsPage.FAB_TEXT) },
                                trailing = { OneChevron() },
                            )
                        }
                    }
                    // The buttons after a dictation work on the text in the field.
                    if (insertionMode == InsertionMode.TEXT_FIELD) TakeChoicesGroups()
                }
            }

            SettingsPage.KEYS -> {
                // Each key has its own switch and page; the switch of both is on the main list.
                run {
                    Group(note = stringResource(R.string.volume_key_note)) {
                        // In the order the keys sit on the phone: volume up above volume down.
                        // Without a field to put the text in, volume up has nothing to work on.
                        if (insertionMode == InsertionMode.TEXT_FIELD) {
                            row { VolumeKeyRow(lower = false, summary = upperSummary) { onOpen(SettingsPage.KEY_UP) } }
                        }
                        row { VolumeKeyRow(lower = true, summary = lowerSummary) { onOpen(SettingsPage.KEY_DOWN) } }
                    }
                }
            }

            // Drawn by the main screen: they need the Brain settings, not this list's switches.
            SettingsPage.KEY_DOWN, SettingsPage.KEY_UP, SettingsPage.FAB_TEXT -> Unit

            SettingsPage.TEXT -> {
                Group {
                    switch(R.string.simple_syntax, R.string.simple_syntax_hint, simpleSyntax, onSimpleSyntax)
                    switch(R.string.no_final_period, R.string.no_final_period_hint, noFinalPeriod, onNoFinalPeriod)
                    switch(R.string.drop_hesitations, R.string.drop_hesitations_hint, dropHesitations, onDropHesitations)
                }
                SectionTitle(R.string.section_insertion)
                Group {
                    radio(R.string.mode_text_field, R.string.mode_text_field_hint, insertionMode == InsertionMode.TEXT_FIELD) {
                        onInsertionMode(InsertionMode.TEXT_FIELD)
                    }
                    radio(R.string.mode_clipboard, R.string.mode_clipboard_hint, insertionMode == InsertionMode.CLIPBOARD) {
                        onInsertionMode(InsertionMode.CLIPBOARD)
                    }
                }
                if (insertionMode == InsertionMode.TEXT_FIELD) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Group { switch(R.string.no_clipboard, R.string.no_clipboard_hint, noClipboard, onNoClipboard) }
                }
            }

            // One model of the two works at any time, so it is a choice and not a switch.
            SettingsPage.SPEECH -> {
                val scope = rememberCoroutineScope()
                val tiny = rememberTinyInUse()
                val newModel = remember { ru.gigapisar.model.ModelManager(context) }.isNewInstalled()
                val gigaName = if (newModel) R.string.model_name else R.string.model_name_old
                val gigaHint = if (newModel) R.string.model_installed_hint else R.string.model_old_hint
                SectionTitle(R.string.speech_model)
                if (ru.gigapisar.speech.TinyAsr.supported) {
                    Group(note = stringResource(R.string.speech_model_note)) {
                        radio(gigaName, gigaHint, tiny == false) {
                            ModelDownload.keepGigaAm()
                            scope.launch { SettingsRepository.setTinyAsr(context, false) }
                        }
                        row { TinyAsrRow(inUse = tiny == true) }
                    }
                } else {
                    Group { row { OneRow(title = stringResource(gigaName), subtitle = stringResource(gigaHint)) } }
                }
            }

            SettingsPage.ABOUT -> {
                val play = remember { if (BuildConfig.SELF_UPDATE) Updates.playStoreIntent(context) else null }
                Group {
                    row { LanguageRow(onLanguageChanged) }
                    link(R.string.about_site, SITE_URL.removePrefix("https://")) { openUrl(context, SITE_URL) }
                    link(R.string.about_source, context.getString(R.string.about_source_hint)) {
                        openUrl(context, SOURCE_URL)
                    }
                    link(R.string.about_licenses, context.getString(R.string.about_licenses_hint)) {
                        openUrl(context, LICENSES_URL)
                    }
                    link(R.string.about_share, null) { share(context) }
                    if (play != null) {
                        link(R.string.about_play, context.getString(R.string.about_play_hint)) {
                            try {
                                context.startActivity(play)
                            } catch (_: Exception) {
                                // The store is there but would not open.
                            }
                        }
                    }
                }
                SectionTitle(R.string.section_permissions)
                Group(build = permissionRows)
            }
        }
    }
}

/** TinyASR is picked and its files are on the phone; null until the setting is read. */
@Composable
private fun rememberTinyInUse(): Boolean? {
    val context = LocalContext.current
    val manager = remember { ModelManager(context) }
    return remember {
        SettingsRepository.tinyAsr(context).combine(ModelDownload.tinyState) { picked, _ -> picked && manager.isTinyInstalled() }
    }.collectAsState(initial = null).value
}

/** The choice of TinyASR: the first tap downloads it, and GigaAM works until it is here. */
@Composable
private fun TinyAsrRow(inUse: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by ModelDownload.tinyState.collectAsState()
    val manager = remember { ModelManager(context) }
    val about = stringResource(R.string.tiny_asr_hint)
    val subtitle =
        when (val s = state) {
            is ModelDownload.State.Running -> about + "\n" + stringResource(R.string.downloading_model, s.percent)
            is ModelDownload.State.Failed -> about + "\n" + stringResource(R.string.download_error, s.reason)
            else -> about
        }
    OneRow(
        title = stringResource(R.string.tiny_asr),
        subtitle = subtitle,
        modifier =
            Modifier.selectable(selected = inUse, role = Role.RadioButton) {
                if (manager.isTinyInstalled()) {
                    scope.launch { SettingsRepository.setTinyAsr(context, true) }
                } else {
                    ModelDownload.startTiny(context)
                }
            },
        trailing = { RadioButton(selected = inUse, onClick = null) },
    )
}

/** The pages of the settings: the short main list and what its rows open. */
internal enum class SettingsPage { MAIN, BUTTON, KEYS, KEY_DOWN, KEY_UP, FAB_TEXT, SPEECH, TEXT, ABOUT }

/**
 * A row that does two things, as Wi-Fi does in the phone's settings: a tap on the switch turns
 * the thing on or off, a tap on the name opens its page.
 */
@Composable
internal fun SwitchAndOpenRow(
    title: Int,
    subtitle: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
) = SwitchAndOpenRow(title, stringResource(subtitle), checked, onChange, onOpen)

@Composable
internal fun SwitchAndOpenRow(
    title: Int,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    subtitleColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
) = SwitchAndOpenRow(stringResource(title), subtitle, checked, onChange, onOpen, subtitleColor)

@Composable
internal fun SwitchAndOpenRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    subtitleColor: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
) {
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
        // The text opens the page, and the chevron says so: without them
        // the row reads as a plain switch.
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .clickable(onClick = onOpen)
                    .padding(start = 20.dp, end = 2.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    color = if (subtitleColor == androidx.compose.ui.graphics.Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else subtitleColor,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            OneChevron()
        }
        Box(
            modifier =
                Modifier
                    .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
                    .padding(start = 0.dp, end = 20.dp, top = 18.dp, bottom = 18.dp),
        ) {
            OneSwitch(checked)
        }
    }
}

/** Rows of one card, collected first so the card can put dividers between those that are shown. */
private class Rows {
    val list = mutableListOf<@Composable () -> Unit>()

    fun row(content: @Composable () -> Unit) {
        list += content
    }

    fun switch(
        title: Int,
        subtitle: Int,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ) = row {
        OneRow(
            title = stringResource(title),
            subtitle = stringResource(subtitle),
            trailing = { OneSwitchTarget(checked, onChange = onChange) },
        )
    }

    fun radio(
        title: Int,
        subtitle: Int,
        selected: Boolean,
        onClick: () -> Unit,
    ) = row {
        OneRow(
            title = stringResource(title),
            subtitle = stringResource(subtitle),
            modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
            trailing = { RadioButton(selected = selected, onClick = null) },
        )
    }

    fun link(
        title: Int,
        subtitle: String?,
        onClick: () -> Unit,
    ) = row {
        OneRow(title = stringResource(title), subtitle = subtitle, modifier = Modifier.clickable(onClick = onClick))
    }
}

@Composable
private fun Group(
    note: String? = null,
    build: Rows.() -> Unit,
) {
    SettingsGroup(rows = Rows().apply(build).list, note = note)
}

@Composable
internal fun SectionTitle(text: Int) {
    Text(
        text = stringResource(text),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 32.dp, end = 20.dp, top = 22.dp, bottom = 2.dp),
    )
}

@Composable
private fun StatusRow(
    title: Int,
    ok: Boolean,
    okText: Int,
    badText: Int,
    onClick: (() -> Unit)?,
    chevron: Boolean = false,
) {
    OneRow(
        title = stringResource(title),
        subtitle = stringResource(if (ok) okText else badText),
        subtitleColor = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
        trailing = if (chevron) ({ OneChevron() }) else null,
    )
}

private fun openUrl(
    context: Context,
    url: String,
) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: Exception) {
        // No browser: nothing to open it with.
    }
}

private fun share(context: Context) {
    val send =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, context.getString(R.string.share_text, DOWNLOAD_URL))
        }
    try {
        context.startActivity(Intent.createChooser(send, null))
    } catch (_: Exception) {
        // Nothing can share text: nothing to do.
    }
}

/** Interface language: the phone's own, Russian or English. A change restarts the screen in the new language. */
@Composable
private fun LanguageRow(onChanged: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val current = AppLanguage.get(context)
    val options =
        listOf(
            AppLanguage.SYSTEM to R.string.language_system,
            AppLanguage.RUSSIAN to R.string.language_ru,
            AppLanguage.ENGLISH to R.string.language_en,
        )
    OneRow(
        title = stringResource(R.string.language),
        subtitle = stringResource(options.first { it.first == current }.second),
        subtitleColor = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable { open = true },
    )
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.language)) },
            text = {
                Column {
                    for ((code, label) in options) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(selected = code == current, role = Role.RadioButton) {
                                        open = false
                                        if (code != current) {
                                            AppLanguage.set(context, code)
                                            onChanged()
                                        }
                                    }.padding(vertical = 10.dp),
                        ) {
                            RadioButton(selected = code == current, onClick = null)
                            Text(stringResource(label), modifier = Modifier.padding(start = 16.dp))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.language_close)) } },
        )
    }
}

/**
 * "Buttons after a dictation": the main switch and, when it is on, one switch for each
 * button. Kept here and stored at once: nothing else on the page depends on them.
 */
@Composable
private fun TakeChoicesGroups() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val choices by SettingsRepository.takeChoices(context).collectAsState(initial = null)
    // Until picked here, the column translates into the language of the volume-down key.
    val brainNow = SettingsRepository.brain(context).collectAsState(initial = null).value
    val brainLanguage = brainNow?.lowerLanguage
    val prompts = brainNow?.prompts
    var pickingLanguage by remember { mutableStateOf(false) }
    val now = choices ?: return
    fun save(next: SettingsRepository.TakeChoices) {
        scope.launch { SettingsRepository.setTakeChoices(context, next) }
    }
    // No switch for the whole column: it shows when any of its buttons is on. Whoever never
    // turned the column on sees every button off; turning one on turns on only that one.
    val all = now.enabled
    fun turn(
        on: Boolean,
        change: (SettingsRepository.TakeChoices) -> SettingsRepository.TakeChoices,
    ) {
        val base =
            if (all || !on) {
                now
            } else {
                now.copy(send = false, tidy = false, shorten = false, translate = false, custom = now.custom.map { it.copy(enabled = false) })
            }
        save(change(base).copy(enabled = true))
    }
    SectionTitle(R.string.take_choices)
    Group(note = stringResource(if (now.strip) R.string.take_choices_strip_note else R.string.take_choices_hint) + "\n\n" +
                stringResource(if (now.strip) R.string.take_choices_strip_brain_note else R.string.take_choices_brain_note)) {
        fun choice(
            title: Int,
            subtitle: Int?,
            checked: Boolean,
            onChange: (Boolean) -> Unit,
        ) = row {
            OneRow(
                title = stringResource(title),
                subtitle = subtitle?.let { stringResource(it) },
                trailing = { OneSwitchTarget(checked, onChange = onChange) },
            )
        }
        // The plate stands by the app's own "Send" and has none.
        if (!now.strip) choice(R.string.take_choice_send, null, all && now.send) { on -> turn(on) { it.copy(send = on) } }
        // A tap on the name opens the Brain's instruction for the button, to read and to change.
        fun withPrompt(
            title: Int,
            kind: Brain.Kind,
            checked: Boolean,
            onChange: (Boolean) -> Unit,
        ) = row {
            SwitchAndOpenRow(
                title = title,
                subtitle = stringResource(if (prompts?.of(kind) != null) R.string.take_choice_prompt_own else R.string.take_choice_prompt_standard),
                checked = checked,
                onChange = onChange,
                onOpen = { PromptEditing.kind = kind },
            )
        }
        withPrompt(R.string.brain_style_tidy, Brain.Kind.TIDY, all && now.tidy) { on -> turn(on) { it.copy(tidy = on) } }
        withPrompt(R.string.brain_style_short, Brain.Kind.SHORTEN, all && now.shorten) { on -> turn(on) { it.copy(shorten = on) } }
        // Its language is picked right here: a tap on the name opens the list.
        row {
            SwitchAndOpenRow(
                title = R.string.brain_style_translate,
                subtitle = stringResource(R.string.take_choice_translate_into, languageName(now.language ?: brainLanguage ?: "")),
                checked = all && now.translate,
                onChange = { on -> turn(on) { it.copy(translate = on) } },
                onOpen = { pickingLanguage = true },
                subtitleColor = MaterialTheme.colorScheme.primary,
            )
        }
    }
    if (all) {
        SectionTitle(R.string.take_choices_place)
        Group {
            radio(R.string.take_choices_strip, R.string.take_choices_strip_hint, now.strip) { save(now.copy(strip = true)) }
            radio(R.string.take_choices_column, R.string.take_choices_column_hint, !now.strip) { save(now.copy(strip = false)) }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Group {
            switch(R.string.take_choices_auto, R.string.take_choices_auto_hint, now.fold) { on ->
                scope.launch { SettingsRepository.setTakeChoicesFold(context, on) }
            }
            row { ChoicesSizeRow(scale = now.scale, onScale = { save(now.copy(scale = it)) }) }
        }
    }
    if (pickingLanguage) {
        TranslateLanguageDialog(
            language = now.language ?: brainLanguage ?: "",
            onChange = { save(now.copy(language = it)) },
            onDismiss = { pickingLanguage = false },
        )
    }

    // Buttons of one's own: a name and what the Brain does with the text, each on its own page.
    SectionTitle(R.string.take_custom_section)
    Group(note = stringResource(R.string.take_custom_note)) {
        now.custom.forEachIndexed { index, custom ->
            row {
                SwitchAndOpenRow(
                    title = custom.name,
                    subtitle = if (custom.instruction.length > 80) custom.instruction.take(80).trimEnd() + "…" else custom.instruction,
                    checked = all && custom.enabled,
                    onChange = { on ->
                        turn(on) { base -> base.copy(custom = base.custom.mapIndexed { i, c -> if (i == index) c.copy(enabled = on) else c }) }
                    },
                    onOpen = { CustomChoiceEditing.index = index },
                )
            }
        }
        if (now.custom.size < SettingsRepository.CUSTOM_CHOICES_MAX) {
            row {
                OneRow(
                    title = stringResource(R.string.take_custom_add),
                    modifier = Modifier.clickable { CustomChoiceEditing.index = -1 },
                    trailing = { OneChevron() },
                )
            }
        }
    }
}

