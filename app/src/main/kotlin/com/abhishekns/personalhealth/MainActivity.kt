package com.abhishekns.personalhealth

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.launch
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhishekns.personalhealth.core.backup.CreateBackupDocumentContract
import com.abhishekns.personalhealth.core.backup.OpenRestoreDocumentContract
import com.abhishekns.personalhealth.core.foundation.ApplicationStartupState
import com.abhishekns.personalhealth.core.model.RecordStatus
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.RevisionChange
import com.abhishekns.personalhealth.core.model.SourceText
import com.abhishekns.personalhealth.core.model.WellnessRecord
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToLong

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    private val createBackup = registerForActivityResult(CreateBackupDocumentContract()) {
        viewModel.onBackupDocument(it)
    }
    private val openRestore = registerForActivityResult(OpenRestoreDocumentContract()) {
        viewModel.onRestoreDocument(it)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            PersonalHealthTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) {
                    viewModel.effects.collect { effect ->
                        when (effect) {
                            is AppEffect.CreateBackupDocument -> createBackup.launch(effect.suggestedName)
                            AppEffect.OpenRestoreDocument -> openRestore.launch()
                        }
                    }
                }
                PersonalHealthApp(state, viewModel)
            }
        }
    }
}

@Composable
private fun PersonalHealthTheme(content: @Composable () -> Unit) {
    val dark = (LocalConfiguration.current.uiMode and 0x30) == 0x20
    MaterialTheme(
        colorScheme = if (dark) {
            darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF7ED9CC))
        } else {
            lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF006B60))
        },
        content = content,
    )
}

@Composable
private fun PersonalHealthApp(state: AppUiState, viewModel: MainViewModel) {
    Surface(Modifier.fillMaxSize()) {
        when (val startup = state.startup) {
            ApplicationStartupState.Loading -> LoadingScreen()
            is ApplicationStartupState.RecoveryRequired -> RecoveryScreen(
                busy = state.busy,
                onRetry = viewModel::retryStartup,
                onReset = viewModel::completeReset,
            )
            is ApplicationStartupState.Ready -> ReadyApp(state, viewModel)
        }
    }
}

@Composable
private fun LoadingScreen() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp).testTag("startup_loading"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.startup_loading), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.status_loading_description))
    }
}

@Composable
private fun RecoveryScreen(
    busy: Boolean,
    onRetry: () -> Unit,
    onReset: () -> Unit,
) {
    var confirmReset by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)
            .testTag("startup_recovery"),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(R.string.recovery_required),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.recovery_plain_language))
        Spacer(Modifier.height(24.dp))
        Button(onClick = onRetry, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_retry))
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { confirmReset = true },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.action_complete_reset))
        }
    }
    if (confirmReset) {
        DeleteAllDialog(
            onDismiss = { confirmReset = false },
            onConfirm = {
                confirmReset = false
                onReset()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadyApp(state: AppUiState, viewModel: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    state.notice?.let { notice ->
        val message = stringResource(notice.stringResource())
        LaunchedEffect(notice) {
            snackbar.showSnackbar(message)
            viewModel.dismissNotice()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (state.screen) {
                            AppScreen.HYDRATION -> stringResource(R.string.hydration_title)
                            AppScreen.EDITOR -> if (state.editingRecord == null) {
                                stringResource(R.string.add_entry_title)
                            } else {
                                stringResource(R.string.correct_entry_title)
                            }
                            AppScreen.DETAIL -> stringResource(R.string.entry_details_title)
                            AppScreen.SETTINGS -> stringResource(R.string.settings_title)
                        },
                    )
                },
                navigationIcon = {
                    if (state.screen == AppScreen.EDITOR || state.screen == AppScreen.DETAIL) {
                        TextButton(onClick = { viewModel.navigate(AppScreen.HYDRATION) }) {
                            Text(stringResource(R.string.action_back))
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (state.screen == AppScreen.HYDRATION || state.screen == AppScreen.SETTINGS) {
                NavigationBar {
                    NavigationBarItem(
                        selected = state.screen == AppScreen.HYDRATION,
                        onClick = { viewModel.navigate(AppScreen.HYDRATION) },
                        icon = { Text(stringResource(R.string.nav_hydration_symbol)) },
                        label = { Text(stringResource(R.string.nav_hydration)) },
                    )
                    NavigationBarItem(
                        selected = state.screen == AppScreen.SETTINGS,
                        onClick = { viewModel.navigate(AppScreen.SETTINGS) },
                        icon = { Text(stringResource(R.string.nav_settings_symbol)) },
                        label = { Text(stringResource(R.string.nav_settings)) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when (state.screen) {
            AppScreen.HYDRATION -> HydrationList(
                records = state.records,
                busy = state.busy,
                onAdd = viewModel::addEntry,
                onSelect = viewModel::viewRecord,
                modifier = Modifier.padding(padding),
            )
            AppScreen.EDITOR -> HydrationEditor(
                editing = state.editingRecord,
                draft = state.editorDraft,
                busy = state.busy,
                validation = state.validation,
                onDraftChange = viewModel::updateEditorDraft,
                onSave = viewModel::saveEntry,
                modifier = Modifier.padding(padding),
            )
            AppScreen.DETAIL -> state.selectedRecord?.let {
                HydrationDetail(
                    record = it,
                    busy = state.busy,
                    onEdit = { viewModel.editRecord(it) },
                    onToggleStatus = { viewModel.toggleEnteredInError(it) },
                    onDelete = { viewModel.deleteRecord(it) },
                    modifier = Modifier.padding(padding),
                )
            } ?: HydrationEmpty(Modifier.padding(padding))
            AppScreen.SETTINGS -> DataToolsScreen(
                state = state,
                viewModel = viewModel,
                modifier = Modifier.padding(padding),
            )
        }
    }
}

@Composable
private fun HydrationList(
    records: List<WellnessRecord<HydrationPayload>>,
    busy: Boolean,
    onAdd: () -> Unit,
    onSelect: (WellnessRecord<HydrationPayload>) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(
            stringResource(R.string.hydration_intro),
            modifier = Modifier.padding(vertical = 12.dp),
        )
        Button(
            onClick = onAdd,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("add_hydration"),
        ) {
            Text(stringResource(R.string.action_add_entry))
        }
        Spacer(Modifier.height(12.dp))
        if (records.isEmpty()) {
            HydrationEmpty(Modifier.fillMaxWidth().weight(1f))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("hydration_list"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(records, key = { it.recordId.value }) { record ->
                    HydrationRecordCard(record, onSelect)
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}

@Composable
private fun HydrationEmpty(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(24.dp).testTag("hydration_empty"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.empty_hydration_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.empty_hydration_body))
    }
}

@Composable
private fun HydrationRecordCard(
    record: WellnessRecord<HydrationPayload>,
    onSelect: (WellnessRecord<HydrationPayload>) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 72.dp)
            .clickable(onClickLabel = stringResource(R.string.action_view_entry)) { onSelect(record) }
            .testTag("hydration_record"),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(formatVolume(record.currentRevision.payload), style = MaterialTheme.typography.titleLarge)
            Text(formatEventTime(record.eventTime))
            if (record.currentRevision.payload.estimated) Text(stringResource(R.string.estimated_status))
            if (record.status == RecordStatus.ENTERED_IN_ERROR) {
                Text(stringResource(R.string.entered_in_error_status))
            }
        }
    }
}

@Composable
private fun HydrationEditor(
    editing: WellnessRecord<HydrationPayload>?,
    draft: HydrationFormInput?,
    busy: Boolean,
    validation: EntryValidationMessage?,
    onDraftChange: (HydrationFormInput) -> Unit,
    onSave: (HydrationFormInput) -> Unit,
    modifier: Modifier = Modifier,
) {
    val form = draft ?: return
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp)
            .testTag("hydration_editor"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.editor_neutral_help))
        OutlinedTextField(
            value = form.volume,
            onValueChange = { onDraftChange(form.copy(volume = it)) },
            label = { Text(stringResource(R.string.volume_label)) },
            supportingText = validation?.let { { Text(stringResource(it.stringResource())) } },
            isError = validation != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("volume_input"),
        )
        Text(stringResource(R.string.unit_label), style = MaterialTheme.typography.labelLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = form.unit == HydrationVolumeUnit.MILLILITER,
                onClick = { onDraftChange(form.copy(unit = HydrationVolumeUnit.MILLILITER)) },
            )
            Text(
                stringResource(R.string.unit_ml),
                modifier = Modifier.clickable {
                    onDraftChange(form.copy(unit = HydrationVolumeUnit.MILLILITER))
                }.padding(12.dp),
            )
            RadioButton(
                selected = form.unit == HydrationVolumeUnit.US_FLUID_OUNCE,
                onClick = { onDraftChange(form.copy(unit = HydrationVolumeUnit.US_FLUID_OUNCE)) },
            )
            Text(
                stringResource(R.string.unit_us_fl_oz),
                modifier = Modifier.clickable {
                    onDraftChange(form.copy(unit = HydrationVolumeUnit.US_FLUID_OUNCE))
                }.padding(12.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = form.estimated,
                onCheckedChange = { onDraftChange(form.copy(estimated = it)) },
            )
            Text(
                stringResource(R.string.estimated_label),
                modifier = Modifier.clickable {
                    onDraftChange(form.copy(estimated = !form.estimated))
                }.padding(12.dp),
            )
        }
        OutlinedTextField(
            value = form.note,
            onValueChange = { onDraftChange(form.copy(note = it)) },
            label = { Text(stringResource(R.string.note_label)) },
            supportingText = { Text(stringResource(R.string.note_help)) },
            modifier = Modifier.fillMaxWidth().testTag("note_input"),
            minLines = 2,
        )
        OutlinedTextField(
            value = form.date,
            onValueChange = { onDraftChange(form.copy(date = it)) },
            label = { Text(stringResource(R.string.date_label)) },
            supportingText = { Text(stringResource(R.string.date_format_help)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("date_input"),
        )
        OutlinedTextField(
            value = form.time,
            onValueChange = { onDraftChange(form.copy(time = it)) },
            label = { Text(stringResource(R.string.time_label)) },
            supportingText = { Text(stringResource(R.string.time_format_help)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("time_input"),
        )
        OutlinedTextField(
            value = form.offset,
            onValueChange = { onDraftChange(form.copy(offset = it)) },
            label = { Text(stringResource(R.string.offset_label)) },
            supportingText = { Text(stringResource(R.string.offset_help)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("offset_input"),
        )
        if (editing != null) {
            OutlinedTextField(
                value = form.correctionReason,
                onValueChange = { onDraftChange(form.copy(correctionReason = it)) },
                label = { Text(stringResource(R.string.correction_reason_label)) },
                supportingText = { Text(stringResource(R.string.correction_reason_help)) },
                modifier = Modifier.fillMaxWidth().testTag("correction_reason"),
            )
        }
        Button(
            onClick = {
                onSave(form)
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("save_hydration"),
        ) {
            Text(
                if (editing == null) {
                    stringResource(R.string.action_save_entry)
                } else {
                    stringResource(R.string.action_save_correction)
                },
            )
        }
    }
}

@Composable
private fun HydrationDetail(
    record: WellnessRecord<HydrationPayload>,
    busy: Boolean,
    onEdit: () -> Unit,
    onToggleStatus: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
            .testTag("hydration_detail"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(formatVolume(record.currentRevision.payload), style = MaterialTheme.typography.headlineMedium)
        LabeledValue(stringResource(R.string.occurred_label), formatEventTime(record.eventTime))
        LabeledValue(
            stringResource(R.string.status_label),
            if (record.status == RecordStatus.ACTIVE) {
                stringResource(R.string.active_status)
            } else {
                stringResource(R.string.entered_in_error_status)
            },
        )
        LabeledValue(stringResource(R.string.source_label), stringResource(R.string.manual_source))
        record.currentRevision.provenance.originalRepresentation?.let { original ->
            val unit = (original.unit as? SourceText.Known)?.value
                ?: stringResource(R.string.unknown_value)
            LabeledValue(
                stringResource(R.string.entered_as_label),
                stringResource(R.string.entered_as_value, original.value, unit),
            )
        }
        LabeledValue(
            stringResource(R.string.revision_label),
            NumberFormat.getIntegerInstance().format(record.currentRevision.number.value),
        )
        record.currentRevision.payload.note?.let {
            LabeledValue(stringResource(R.string.note_label), it)
        }
        Text(
            stringResource(R.string.history_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        record.revisions.asReversed().forEach { revision ->
            val change = revision.change
            Text(
                if (change is RevisionChange.Correction) {
                    stringResource(
                        R.string.correction_history_item,
                        revision.number.value,
                        change.changedFields.joinToString { it.value },
                        change.reason.orEmpty(),
                    )
                } else {
                    stringResource(R.string.created_history_item, revision.number.value)
                },
            )
        }
        Button(onClick = onEdit, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_correct_entry))
        }
        FilledTonalButton(
            onClick = onToggleStatus,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (record.status == RecordStatus.ACTIVE) {
                    stringResource(R.string.action_mark_entered_in_error)
                } else {
                    stringResource(R.string.action_restore_active)
                },
            )
        }
        OutlinedButton(
            onClick = { confirmDelete = true },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("delete_entry"),
        ) {
            Text(stringResource(R.string.action_delete_entry))
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_entry_confirmation_title)) },
            text = { Text(stringResource(R.string.delete_entry_confirmation_body)) },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    modifier = Modifier.testTag("confirm_delete_entry"),
                ) {
                    Text(stringResource(R.string.action_delete_entry))
                }
            },
        )
    }
}

@Composable
private fun DataToolsScreen(
    state: AppUiState,
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
) {
    var backupPassphrase by remember { mutableStateOf("") }
    var backupConfirmation by remember { mutableStateOf("") }
    var restorePassphrase by remember { mutableStateOf("") }
    var confirmAllDeletion by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(16.dp)
            .testTag("data_tools"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeading(stringResource(R.string.backup_title))
        Text(stringResource(R.string.backup_explanation))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = true, onCheckedChange = null)
            Text(
                pluralStringResource(
                    R.plurals.backup_hydration_count,
                    state.backupCount ?: 0,
                    state.backupCount ?: 0,
                ),
            )
        }
        SecretField(
            value = backupPassphrase,
            onValueChange = { backupPassphrase = it },
            label = stringResource(R.string.backup_passphrase_label),
            tag = "backup_passphrase",
        )
        SecretField(
            value = backupConfirmation,
            onValueChange = { backupConfirmation = it },
            label = stringResource(R.string.backup_passphrase_confirmation_label),
            tag = "backup_passphrase_confirmation",
        )
        Text(stringResource(R.string.passphrase_creation_help))
        Button(
            onClick = {
                viewModel.requestBackup(backupPassphrase, backupConfirmation)
                backupPassphrase = ""
                backupConfirmation = ""
            },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().testTag("create_backup"),
        ) {
            Text(stringResource(R.string.action_create_backup))
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SectionHeading(stringResource(R.string.restore_title))
        Text(stringResource(R.string.restore_explanation))
        SecretField(
            value = restorePassphrase,
            onValueChange = { restorePassphrase = it },
            label = stringResource(R.string.restore_passphrase_label),
            tag = "restore_passphrase",
        )
        Button(
            onClick = {
                viewModel.requestRestore(restorePassphrase)
                restorePassphrase = ""
            },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().testTag("open_restore"),
        ) {
            Text(stringResource(R.string.action_open_backup))
        }
        state.restorePreview?.let { preview ->
            Card(Modifier.fillMaxWidth().testTag("restore_preview")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.restore_preview_title), style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = state.restoreSelected,
                            onCheckedChange = viewModel::setRestoreSelected,
                        )
                        Text(
                            pluralStringResource(
                                R.plurals.restore_hydration_count,
                                preview.categories.firstOrNull()?.recordCount ?: 0,
                                preview.categories.firstOrNull()?.recordCount ?: 0,
                            ),
                        )
                    }
                    Text(stringResource(R.string.restore_conflict_count, preview.conflicts.size))
                    Text(stringResource(R.string.conflict_policy_title), style = MaterialTheme.typography.labelLarge)
                    PolicyChoice(
                        selected = state.restorePolicy == RestorePolicyChoice.KEEP_LOCAL,
                        text = stringResource(R.string.conflict_keep_local),
                        onSelect = { viewModel.setRestorePolicy(RestorePolicyChoice.KEEP_LOCAL) },
                    )
                    PolicyChoice(
                        selected = state.restorePolicy == RestorePolicyChoice.SEPARATE_COPY_WHERE_ALLOWED,
                        text = stringResource(R.string.conflict_separate_copy),
                        onSelect = {
                            viewModel.setRestorePolicy(RestorePolicyChoice.SEPARATE_COPY_WHERE_ALLOWED)
                        },
                    )
                    Text(stringResource(R.string.restore_confirmation_help))
                    Button(
                        onClick = viewModel::confirmRestore,
                        enabled = !state.busy && state.restoreSelected,
                        modifier = Modifier.fillMaxWidth().testTag("confirm_restore"),
                    ) {
                        Text(stringResource(R.string.action_confirm_restore))
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SectionHeading(stringResource(R.string.delete_all_title))
        Text(stringResource(R.string.delete_confirmation_scope))
        Text(stringResource(R.string.delete_confirmation_external_backups))
        OutlinedButton(
            onClick = { confirmAllDeletion = true },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth().testTag("delete_all_data"),
        ) {
            Text(stringResource(R.string.action_delete_local_data))
        }
        Spacer(Modifier.height(20.dp))
    }
    if (confirmAllDeletion) {
        DeleteAllDialog(
            onDismiss = { confirmAllDeletion = false },
            onConfirm = {
                confirmAllDeletion = false
                viewModel.completeReset()
            },
        )
    }
}

@Composable
private fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    tag: String,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

@Composable
private fun PolicyChoice(selected: Boolean, text: String, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect).sizeIn(minHeight = 48.dp),
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(text)
    }
}

@Composable
private fun DeleteAllDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_confirmation_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.delete_confirmation_scope))
                Text(stringResource(R.string.delete_confirmation_external_backups))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
        confirmButton = {
            Button(onClick = onConfirm, modifier = Modifier.testTag("confirm_delete_all")) {
                Text(stringResource(R.string.action_delete_local_data))
            }
        },
    )
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun LabeledValue(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(value)
    }
}

@Composable
private fun formatVolume(payload: HydrationPayload): String {
    val milliliters = payload.volumeMicroliters / 1000.0
    val formatter = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 3 }
    return stringResource(R.string.volume_ml_display, formatter.format(milliliters))
}

@Composable
private fun formatEventTime(time: RecordTime): String {
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    return when (time) {
        is RecordTime.OffsetDateTimeValue -> formatter.format(
            time.localDateTime.atOffset(time.offset),
        )
        is RecordTime.InstantValue -> formatter.format(time.instant.atZone(ZoneId.systemDefault()))
        is RecordTime.DateOnly -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(time.date)
    }
}

private fun UiNotice.stringResource(): Int = when (this) {
    UiNotice.ENTRY_SAVED -> R.string.notice_entry_saved
    UiNotice.ENTRY_CORRECTED -> R.string.notice_entry_corrected
    UiNotice.STATUS_CHANGED -> R.string.notice_status_changed
    UiNotice.ENTRY_DELETED -> R.string.notice_entry_deleted
    UiNotice.BACKUP_COMPLETE -> R.string.notice_backup_complete
    UiNotice.BACKUP_CANCELLED -> R.string.notice_backup_cancelled
    UiNotice.BACKUP_FAILED -> R.string.notice_backup_failed
    UiNotice.BACKUP_UNVERIFIED_ARTIFACT -> R.string.notice_backup_unverified_artifact
    UiNotice.RESTORE_CANCELLED -> R.string.notice_restore_cancelled
    UiNotice.RESTORE_FAILED -> R.string.notice_restore_failed
    UiNotice.RESTORE_COMPLETE -> R.string.notice_restore_complete
    UiNotice.RESTORE_CLEANUP_WARNING -> R.string.notice_restore_cleanup_warning
    UiNotice.DELETION_COMPLETE -> R.string.notice_deletion_complete
    UiNotice.OPERATION_FAILED -> R.string.notice_operation_failed
    UiNotice.PASSPHRASES_DO_NOT_MATCH -> R.string.notice_passphrases_do_not_match
    UiNotice.PASSPHRASE_INVALID -> R.string.notice_passphrase_invalid
    UiNotice.CORRECTION_REASON_REQUIRED -> R.string.notice_correction_reason_required
    UiNotice.NO_CHANGES -> R.string.notice_no_changes
    UiNotice.INVALID_DATE_TIME -> R.string.notice_invalid_date_time
}

private fun EntryValidationMessage.stringResource(): Int = when (this) {
    EntryValidationMessage.MISSING_VOLUME -> R.string.validation_missing_volume
    EntryValidationMessage.INVALID_VOLUME -> R.string.validation_invalid_volume
    EntryValidationMessage.VOLUME_OUT_OF_RANGE -> R.string.validation_volume_range
    EntryValidationMessage.NOTE_TOO_LONG -> R.string.validation_note_too_long
}
