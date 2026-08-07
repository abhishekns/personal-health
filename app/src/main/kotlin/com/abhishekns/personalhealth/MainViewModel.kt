package com.abhishekns.personalhealth

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.abhishekns.personalhealth.core.backup.BackupDocumentSelection
import com.abhishekns.personalhealth.core.backup.BackupResult
import com.abhishekns.personalhealth.core.backup.MutableBackupPassphrase
import com.abhishekns.personalhealth.core.backup.RestoreConfirmation
import com.abhishekns.personalhealth.core.backup.RestoreConflict
import com.abhishekns.personalhealth.core.backup.RestoreConflictResolution
import com.abhishekns.personalhealth.core.backup.RestoreDocumentSelection
import com.abhishekns.personalhealth.core.backup.RestorePreview
import com.abhishekns.personalhealth.core.backup.RestorePreviewResult
import com.abhishekns.personalhealth.core.backup.RestoreResult
import com.abhishekns.personalhealth.core.backup.RestoreSession
import com.abhishekns.personalhealth.core.data.ChangeRecordStatusCommand
import com.abhishekns.personalhealth.core.data.ChangeRecordStatusResult
import com.abhishekns.personalhealth.core.data.CorrectRecordCommand
import com.abhishekns.personalhealth.core.data.CorrectRecordResult
import com.abhishekns.personalhealth.core.data.CreateRecordResult
import com.abhishekns.personalhealth.core.data.DeleteRecordCommand
import com.abhishekns.personalhealth.core.data.DeleteRecordResult
import com.abhishekns.personalhealth.core.data.RecordQuery
import com.abhishekns.personalhealth.core.data.expectedVersion
import com.abhishekns.personalhealth.core.domain.CreateRecordCommand
import com.abhishekns.personalhealth.core.foundation.ApplicationStartupState
import com.abhishekns.personalhealth.core.foundation.CompleteResetActionResult
import com.abhishekns.personalhealth.core.foundation.DestructiveActionDecision
import com.abhishekns.personalhealth.core.model.AcquisitionEvent
import com.abhishekns.personalhealth.core.model.AcquisitionMethod
import com.abhishekns.personalhealth.core.model.FieldPath
import com.abhishekns.personalhealth.core.model.OriginType
import com.abhishekns.personalhealth.core.model.OriginalRepresentation
import com.abhishekns.personalhealth.core.model.Provenance
import com.abhishekns.personalhealth.core.model.RecordStatus
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.SourceText
import com.abhishekns.personalhealth.core.model.TimePrecision
import com.abhishekns.personalhealth.core.model.TransformationStep
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import com.abhishekns.personalhealth.core.model.WellnessRecord
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class AppScreen {
    HYDRATION,
    EDITOR,
    DETAIL,
    SETTINGS,
}

enum class UiNotice {
    ENTRY_SAVED,
    ENTRY_CORRECTED,
    STATUS_CHANGED,
    ENTRY_DELETED,
    BACKUP_COMPLETE,
    BACKUP_CANCELLED,
    BACKUP_FAILED,
    BACKUP_UNVERIFIED_ARTIFACT,
    RESTORE_CANCELLED,
    RESTORE_FAILED,
    RESTORE_COMPLETE,
    RESTORE_CLEANUP_WARNING,
    DELETION_COMPLETE,
    OPERATION_FAILED,
    PASSPHRASES_DO_NOT_MATCH,
    PASSPHRASE_INVALID,
    CORRECTION_REASON_REQUIRED,
    NO_CHANGES,
    INVALID_DATE_TIME,
}

enum class EntryValidationMessage {
    MISSING_VOLUME,
    INVALID_VOLUME,
    VOLUME_OUT_OF_RANGE,
    NOTE_TOO_LONG,
}

enum class RestorePolicyChoice {
    KEEP_LOCAL,
    SEPARATE_COPY_WHERE_ALLOWED,
}

data class HydrationFormInput(
    val volume: String,
    val unit: HydrationVolumeUnit,
    val estimated: Boolean,
    val note: String,
    val date: String,
    val time: String,
    val offset: String,
    val correctionReason: String,
)

data class AppUiState(
    val startup: ApplicationStartupState = ApplicationStartupState.Loading,
    val screen: AppScreen = AppScreen.HYDRATION,
    val records: List<WellnessRecord<HydrationPayload>> = emptyList(),
    val selectedRecord: WellnessRecord<HydrationPayload>? = null,
    val editingRecord: WellnessRecord<HydrationPayload>? = null,
    val editorDraft: HydrationFormInput? = null,
    val busy: Boolean = false,
    val notice: UiNotice? = null,
    val validation: EntryValidationMessage? = null,
    val backupCount: Int? = null,
    val restorePreview: RestorePreview? = null,
    val restoreSelected: Boolean = true,
    val restorePolicy: RestorePolicyChoice = RestorePolicyChoice.KEEP_LOCAL,
)

sealed interface AppEffect {
    data class CreateBackupDocument(val suggestedName: String) : AppEffect
    data object OpenRestoreDocument : AppEffect
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PersonalHealthApplication
    private val mutableState = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = mutableState
        .stateIn(viewModelScope, SharingStarted.Eagerly, mutableState.value)
    private val effectChannel = Channel<AppEffect>(Channel.BUFFERED)
    val effects = effectChannel.receiveAsFlow()

    private var runtime: WellnessRuntime? = null
    private var pendingBackupPassphrase: MutableBackupPassphrase? = null
    private var pendingRestorePassphrase: MutableBackupPassphrase? = null
    private var restoreSession: RestoreSession? = null

    init {
        viewModelScope.launch {
            app.startup.state.collectLatest { startup ->
                mutableState.value = mutableState.value.copy(startup = startup, busy = false)
                if (startup is ApplicationStartupState.Ready) observeRecords()
                else runtime = null
            }
        }
    }

    fun navigate(screen: AppScreen) {
        mutableState.value = mutableState.value.copy(
            screen = screen,
            selectedRecord = if (screen == AppScreen.DETAIL) mutableState.value.selectedRecord else null,
            editingRecord = if (screen == AppScreen.EDITOR) mutableState.value.editingRecord else null,
            editorDraft = if (screen == AppScreen.EDITOR) mutableState.value.editorDraft else null,
            validation = null,
            notice = null,
        )
        if (screen == AppScreen.SETTINGS) refreshBackupPreview()
    }

    fun addEntry() {
        mutableState.value = mutableState.value.copy(
            screen = AppScreen.EDITOR,
            editingRecord = null,
            editorDraft = newHydrationDraft(),
            validation = null,
            notice = null,
        )
    }

    fun viewRecord(record: WellnessRecord<HydrationPayload>) {
        mutableState.value = mutableState.value.copy(
            screen = AppScreen.DETAIL,
            selectedRecord = record,
            notice = null,
        )
    }

    fun editRecord(record: WellnessRecord<HydrationPayload>) {
        mutableState.value = mutableState.value.copy(
            screen = AppScreen.EDITOR,
            editingRecord = record,
            editorDraft = record.toHydrationDraft(),
            validation = null,
            notice = null,
        )
    }

    fun dismissNotice() {
        mutableState.value = mutableState.value.copy(notice = null)
    }

    fun updateEditorDraft(draft: HydrationFormInput) {
        mutableState.value = mutableState.value.copy(editorDraft = draft)
    }

    fun retryStartup() {
        viewModelScope.launch { app.startup.retry() }
    }

    fun completeReset() {
        viewModelScope.launch {
            mutableState.value = mutableState.value.copy(busy = true)
            val result = app.startup.completeReset(DestructiveActionDecision.CONFIRM)
            val completed = result is CompleteResetActionResult.Attempted &&
                result.state is ApplicationStartupState.Ready
            closeRestoreSession()
            pendingBackupPassphrase?.close()
            pendingBackupPassphrase = null
            pendingRestorePassphrase?.close()
            pendingRestorePassphrase = null
            mutableState.value = mutableState.value.copy(
                busy = false,
                screen = if (completed) AppScreen.HYDRATION else mutableState.value.screen,
                notice = if (completed) UiNotice.DELETION_COMPLETE else null,
                restorePreview = null,
                editorDraft = if (completed) null else mutableState.value.editorDraft,
            )
        }
    }

    fun saveEntry(input: HydrationFormInput) {
        val validation = HydrationRules.validate(
            decimalInput = input.volume,
            unit = input.unit,
            noteInput = input.note,
            decimalSeparator = DecimalFormatSymbols.getInstance().decimalSeparator,
        )
        if (validation is HydrationPayloadValidation.Invalid) {
            mutableState.value = mutableState.value.copy(validation = validation.error.ui())
            return
        }
        val valid = validation as HydrationPayloadValidation.Valid
        val eventTime = parseEventTime(input) ?: run {
            mutableState.value = mutableState.value.copy(notice = UiNotice.INVALID_DATE_TIME)
            return
        }
        val payload = valid.payload.copy(estimated = input.estimated)
        val editing = mutableState.value.editingRecord
        if (editing != null && input.correctionReason.trim().isEmpty()) {
            mutableState.value = mutableState.value.copy(notice = UiNotice.CORRECTION_REASON_REQUIRED)
            return
        }
        viewModelScope.launch {
            val currentRuntime = requireRuntime() ?: return@launch
            mutableState.value = mutableState.value.copy(busy = true, validation = null, notice = null)
            if (editing == null) {
                val committedAt = Instant.now()
                val provenance = manualProvenance(valid, input.unit, committedAt)
                val result = currentRuntime.hydrationRepository.create(
                    CreateRecordCommand(
                        recordType = HydrationBackupContract.recordType,
                        schemaVersion = HydrationBackupContract.schemaVersion,
                        eventTime = eventTime,
                        provenance = provenance,
                        payload = payload,
                        committedAt = committedAt,
                    ),
                )
                mutableState.value = when (result) {
                    is CreateRecordResult.Created -> mutableState.value.copy(
                        busy = false,
                        screen = AppScreen.HYDRATION,
                        editorDraft = null,
                        notice = UiNotice.ENTRY_SAVED,
                    )
                    else -> mutableState.value.copy(busy = false, notice = UiNotice.OPERATION_FAILED)
                }
            } else {
                correct(editing, payload, eventTime, valid, input)
            }
        }
    }

    fun toggleEnteredInError(record: WellnessRecord<HydrationPayload>) {
        viewModelScope.launch {
            val repository = requireRuntime()?.hydrationRepository ?: return@launch
            mutableState.value = mutableState.value.copy(busy = true, notice = null)
            val changedAt = nextInstant(record.modifiedAt)
            val command = ChangeRecordStatusCommand(record.recordId, record.expectedVersion(), changedAt)
            val result = if (record.status == RecordStatus.ACTIVE) {
                repository.markEnteredInError(command)
            } else {
                repository.restoreEnteredInError(command)
            }
            mutableState.value = when (result) {
                is ChangeRecordStatusResult.Changed -> mutableState.value.copy(
                    busy = false,
                    selectedRecord = result.record,
                    notice = UiNotice.STATUS_CHANGED,
                )
                else -> mutableState.value.copy(busy = false, notice = UiNotice.OPERATION_FAILED)
            }
        }
    }

    fun deleteRecord(record: WellnessRecord<HydrationPayload>) {
        viewModelScope.launch {
            val repository = requireRuntime()?.hydrationRepository ?: return@launch
            mutableState.value = mutableState.value.copy(busy = true, notice = null)
            val result = repository.permanentlyDelete(
                DeleteRecordCommand(record.recordId, record.expectedVersion(), nextInstant(record.modifiedAt)),
            )
            mutableState.value = when (result) {
                DeleteRecordResult.Deleted -> mutableState.value.copy(
                    busy = false,
                    screen = AppScreen.HYDRATION,
                    selectedRecord = null,
                    notice = UiNotice.ENTRY_DELETED,
                )
                else -> mutableState.value.copy(busy = false, notice = UiNotice.OPERATION_FAILED)
            }
        }
    }

    fun requestBackup(passphraseText: String, confirmationText: String) {
        val passphrase = passphraseText.toCharArray()
        val confirmation = confirmationText.toCharArray()
        try {
            if (!passphrase.contentEquals(confirmation)) {
                mutableState.value = mutableState.value.copy(notice = UiNotice.PASSPHRASES_DO_NOT_MATCH)
                return
            }
            val owner = MutableBackupPassphrase.forBackupCreation(passphrase)
            pendingBackupPassphrase?.close()
            pendingBackupPassphrase = owner
            viewModelScope.launch {
                val currentRuntime = requireRuntime() ?: return@launch
                mutableState.value = mutableState.value.copy(busy = true, notice = null)
                try {
                    val preview = currentRuntime.backup.preview(setOf(HydrationBackupContract.categoryId))
                    mutableState.value = mutableState.value.copy(
                        busy = false,
                        backupCount = preview.counts[HydrationBackupContract.categoryId] ?: 0,
                    )
                    effectChannel.send(AppEffect.CreateBackupDocument("personal-health-backup"))
                } catch (_: Exception) {
                    pendingBackupPassphrase?.close()
                    pendingBackupPassphrase = null
                    mutableState.value = mutableState.value.copy(
                        busy = false,
                        notice = UiNotice.BACKUP_FAILED,
                    )
                }
            }
        } catch (_: IllegalArgumentException) {
            mutableState.value = mutableState.value.copy(notice = UiNotice.PASSPHRASE_INVALID)
        } finally {
            passphrase.fill('\u0000')
            confirmation.fill('\u0000')
        }
    }

    fun onBackupDocument(selection: BackupDocumentSelection) {
        val owner = pendingBackupPassphrase ?: return
        pendingBackupPassphrase = null
        viewModelScope.launch {
            val currentRuntime = requireRuntime()
            if (currentRuntime == null) {
                owner.close()
                return@launch
            }
            mutableState.value = mutableState.value.copy(busy = true, notice = null)
            val result = currentRuntime.backup.create(
                selected = setOf(HydrationBackupContract.categoryId),
                passphrase = owner,
                document = app.backupDocumentGateway.bind(selection),
            )
            mutableState.value = when (result) {
                is BackupResult.Success -> mutableState.value.copy(
                    busy = false,
                    notice = UiNotice.BACKUP_COMPLETE,
                )
                is BackupResult.Failure -> mutableState.value.copy(
                    busy = false,
                    notice = when {
                        result.unverifiedArtifactMayRemain -> UiNotice.BACKUP_UNVERIFIED_ARTIFACT
                        result.reason is com.abhishekns.personalhealth.core.backup.BackupFailure.Cancelled ->
                            UiNotice.BACKUP_CANCELLED
                        else -> UiNotice.BACKUP_FAILED
                    },
                )
            }
        }
    }

    fun requestRestore(passphraseText: String) {
        val passphrase = passphraseText.toCharArray()
        try {
            val owner = MutableBackupPassphrase.forRestore(passphrase)
            pendingRestorePassphrase?.close()
            pendingRestorePassphrase = owner
            viewModelScope.launch { effectChannel.send(AppEffect.OpenRestoreDocument) }
        } catch (_: IllegalArgumentException) {
            mutableState.value = mutableState.value.copy(notice = UiNotice.PASSPHRASE_INVALID)
        } finally {
            passphrase.fill('\u0000')
        }
    }

    fun onRestoreDocument(selection: RestoreDocumentSelection) {
        val owner = pendingRestorePassphrase ?: return
        pendingRestorePassphrase = null
        viewModelScope.launch {
            val currentRuntime = requireRuntime()
            if (currentRuntime == null) {
                owner.close()
                return@launch
            }
            mutableState.value = mutableState.value.copy(busy = true, notice = null)
            if (!closeRestoreSession()) {
                mutableState.value = mutableState.value.copy(
                    busy = false,
                    notice = UiNotice.RESTORE_CLEANUP_WARNING,
                )
                app.startup.retry()
                return@launch
            }
            val result = currentRuntime.restore.preview(
                app.backupDocumentGateway.bind(selection),
                owner,
            )
            mutableState.value = when (result) {
                is RestorePreviewResult.Ready -> {
                    restoreSession = result.session
                    mutableState.value.copy(
                        busy = false,
                        restorePreview = result.session.preview,
                        restoreSelected = true,
                    )
                }
                is RestorePreviewResult.Failure -> mutableState.value.copy(
                    busy = false,
                    notice = when {
                        result.plaintextCleanupFailed -> UiNotice.RESTORE_CLEANUP_WARNING
                        result.reason is com.abhishekns.personalhealth.core.backup.RestoreFailure.Cancelled ->
                            UiNotice.RESTORE_CANCELLED
                        else -> UiNotice.RESTORE_FAILED
                    },
                )
            }
            if (result is RestorePreviewResult.Failure && result.plaintextCleanupFailed) {
                app.startup.retry()
            }
        }
    }

    fun setRestoreSelected(selected: Boolean) {
        mutableState.value = mutableState.value.copy(restoreSelected = selected)
    }

    fun setRestorePolicy(policy: RestorePolicyChoice) {
        mutableState.value = mutableState.value.copy(restorePolicy = policy)
    }

    fun confirmRestore() {
        val session = restoreSession ?: return
        val preview = mutableState.value.restorePreview ?: return
        viewModelScope.launch {
            mutableState.value = mutableState.value.copy(busy = true, notice = null)
            val selected = if (mutableState.value.restoreSelected) {
                setOf(HydrationBackupContract.categoryId)
            } else {
                emptySet()
            }
            val resolutions = preview.conflicts.associate { conflict ->
                conflict.incomingRecordId to conflict.resolution(mutableState.value.restorePolicy)
            }
            val result = session.confirm(RestoreConfirmation(selected, resolutions))
            restoreSession = null
            mutableState.value = when (result) {
                is RestoreResult.Success -> mutableState.value.copy(
                    busy = false,
                    restorePreview = null,
                    notice = if (result.plaintextCleanupFailed) {
                        UiNotice.RESTORE_CLEANUP_WARNING
                    } else {
                        UiNotice.RESTORE_COMPLETE
                    },
                )
                is RestoreResult.Failure -> mutableState.value.copy(
                    busy = false,
                    restorePreview = null,
                    notice = if (result.plaintextCleanupFailed) {
                        UiNotice.RESTORE_CLEANUP_WARNING
                    } else {
                        UiNotice.RESTORE_FAILED
                    },
                )
            }
            if (
                (result is RestoreResult.Success && result.plaintextCleanupFailed) ||
                (result is RestoreResult.Failure && result.plaintextCleanupFailed)
            ) {
                app.startup.retry()
            }
        }
    }

    private suspend fun observeRecords() {
        val currentRuntime = app.wellnessRuntime()
        runtime = currentRuntime
        currentRuntime.hydrationRepository.observe(
            RecordQuery(HydrationBackupContract.recordType, includeEnteredInError = true),
        ).collect { records ->
            val selectedId = mutableState.value.selectedRecord?.recordId
            mutableState.value = mutableState.value.copy(
                records = records.sortedByDescending { it.eventTime.normalizedInstant },
                selectedRecord = selectedId?.let { id -> records.firstOrNull { it.recordId == id } },
            )
        }
    }

    private suspend fun requireRuntime(): WellnessRuntime? {
        runtime?.let { return it }
        return try {
            app.wellnessRuntime().also { runtime = it }
        } catch (_: IllegalStateException) {
            mutableState.value = mutableState.value.copy(busy = false, notice = UiNotice.OPERATION_FAILED)
            null
        }
    }

    private suspend fun correct(
        editing: WellnessRecord<HydrationPayload>,
        payload: HydrationPayload,
        eventTime: RecordTime,
        valid: HydrationPayloadValidation.Valid,
        input: HydrationFormInput,
    ) {
        val fields = changedFields(editing, payload, eventTime)
        if (fields.isEmpty()) {
            mutableState.value = mutableState.value.copy(busy = false, notice = UiNotice.NO_CHANGES)
            return
        }
        val correctedAt = nextInstant(editing.modifiedAt)
        val provenance = manualProvenance(valid, input.unit, correctedAt).copy(
            acquisitionHistory = editing.currentRevision.provenance.acquisitionHistory,
        )
        val result = requireNotNull(runtime).hydrationRepository.correct(
            CorrectRecordCommand(
                recordId = editing.recordId,
                expectedVersion = editing.expectedVersion(),
                replacement = payload,
                changedFields = fields,
                correctedAt = correctedAt,
                replacementEventTime = eventTime,
                replacementProvenance = provenance,
                reason = input.correctionReason.trim(),
            ),
        )
        mutableState.value = when (result) {
            is CorrectRecordResult.Corrected -> mutableState.value.copy(
                busy = false,
                screen = AppScreen.DETAIL,
                editingRecord = null,
                editorDraft = null,
                selectedRecord = result.record,
                notice = UiNotice.ENTRY_CORRECTED,
            )
            else -> mutableState.value.copy(busy = false, notice = UiNotice.OPERATION_FAILED)
        }
    }

    private fun refreshBackupPreview() {
        viewModelScope.launch {
            val currentRuntime = requireRuntime() ?: return@launch
            try {
                val preview = currentRuntime.backup.preview(setOf(HydrationBackupContract.categoryId))
                mutableState.value = mutableState.value.copy(
                    backupCount = preview.counts[HydrationBackupContract.categoryId] ?: 0,
                )
            } catch (_: Exception) {
                mutableState.value = mutableState.value.copy(notice = UiNotice.BACKUP_FAILED)
            }
        }
    }

    override fun onCleared() {
        pendingBackupPassphrase?.close()
        pendingRestorePassphrase?.close()
        closeRestoreSession()
        super.onCleared()
    }

    private fun closeRestoreSession(): Boolean {
        val session = restoreSession ?: return true
        restoreSession = null
        return try {
            session.close()
            true
        } catch (_: IllegalStateException) {
            false
        }
    }
}

private fun HydrationValidationError.ui(): EntryValidationMessage = when (this) {
    HydrationValidationError.MissingVolume -> EntryValidationMessage.MISSING_VOLUME
    HydrationValidationError.InvalidVolume -> EntryValidationMessage.INVALID_VOLUME
    HydrationValidationError.VolumeOutOfRange -> EntryValidationMessage.VOLUME_OUT_OF_RANGE
    HydrationValidationError.NoteTooLong -> EntryValidationMessage.NOTE_TOO_LONG
}

private fun parseEventTime(input: HydrationFormInput): RecordTime? =
    try {
        val local = LocalDateTime.of(LocalDate.parse(input.date), LocalTime.parse(input.time))
        val offset = if (input.offset.isBlank()) {
            ZoneId.systemDefault().rules.getValidOffsets(local).singleOrNull() ?: return null
        } else {
            ZoneOffset.of(input.offset)
        }
        when (
            val result = RecordTime.offsetDateTime(
                local,
                offset,
                TimePrecision.MINUTE,
            )
        ) {
            is ValidationOutcome.Valid -> result.value
            is ValidationOutcome.Invalid -> null
        }
    } catch (_: java.time.DateTimeException) {
        null
    }

private fun newHydrationDraft(): HydrationFormInput {
    val now = LocalDateTime.now().withSecond(0).withNano(0)
    return HydrationFormInput(
        volume = "",
        unit = HydrationVolumeUnit.MILLILITER,
        estimated = false,
        note = "",
        date = now.toLocalDate().toString(),
        time = now.toLocalTime().toString(),
        offset = "",
        correctionReason = "",
    )
}

private fun WellnessRecord<HydrationPayload>.toHydrationDraft(): HydrationFormInput {
    val original = currentRevision.provenance.originalRepresentation
    val unit = (original?.unit as? SourceText.Known)?.value
    val occurrence = eventTime as RecordTime.OffsetDateTimeValue
    return HydrationFormInput(
        volume = original?.value.orEmpty(),
        unit = if (unit == "US fl oz") {
            HydrationVolumeUnit.US_FLUID_OUNCE
        } else {
            HydrationVolumeUnit.MILLILITER
        },
        estimated = currentRevision.payload.estimated,
        note = currentRevision.payload.note.orEmpty(),
        date = occurrence.localDateTime.toLocalDate().toString(),
        time = occurrence.localDateTime.toLocalTime().toString(),
        offset = occurrence.offset.id,
        correctionReason = "",
    )
}

private fun manualProvenance(
    valid: HydrationPayloadValidation.Valid,
    unit: HydrationVolumeUnit,
    occurredAt: Instant,
): Provenance =
    Provenance(
        originType = OriginType.MANUAL,
        acquisitionHistory = listOf(AcquisitionEvent(AcquisitionMethod.MANUAL_ENTRY, occurredAt)),
        originalRepresentation = OriginalRepresentation(
            value = valid.originalValue,
            unit = SourceText.Known(valid.originalUnit),
        ),
        transformations = if (unit == HydrationVolumeUnit.US_FLUID_OUNCE) {
            listOf(TransformationStep("us-fluid-ounce-to-microliter", "1", occurredAt))
        } else {
            emptyList()
        },
    )

private fun changedFields(
    record: WellnessRecord<HydrationPayload>,
    replacement: HydrationPayload,
    eventTime: RecordTime,
): Set<FieldPath> = buildSet {
    val current = record.currentRevision.payload
    if (current.volumeMicroliters != replacement.volumeMicroliters) add(field("volumeMicroliters"))
    if (current.estimated != replacement.estimated) add(field("estimated"))
    if (current.note != replacement.note) add(field("note"))
    if (record.eventTime != eventTime) add(field("eventTime"))
}

private fun field(value: String): FieldPath =
    (FieldPath.parse(value) as ValidationOutcome.Valid).value

private fun nextInstant(current: Instant): Instant {
    val now = Instant.now()
    return if (now.isAfter(current)) now else current.plusNanos(1)
}

private fun RestoreConflict.resolution(policy: RestorePolicyChoice): RestoreConflictResolution =
    when (policy) {
        RestorePolicyChoice.KEEP_LOCAL -> RestoreConflictResolution.KEEP_LOCAL
        RestorePolicyChoice.SEPARATE_COPY_WHERE_ALLOWED -> when (this) {
            is RestoreConflict.RecordIdentity ->
                if (separateCopyAllowed) {
                    RestoreConflictResolution.RESTORE_SEPARATE_COPY
                } else {
                    RestoreConflictResolution.KEEP_LOCAL
                }
            is RestoreConflict.RevisionIdentity ->
                if (separateCopyAllowed) {
                    RestoreConflictResolution.RESTORE_SEPARATE_COPY
                } else {
                    RestoreConflictResolution.KEEP_LOCAL
                }
            is RestoreConflict.SourceIdentity -> RestoreConflictResolution.KEEP_LOCAL
        }
    }
