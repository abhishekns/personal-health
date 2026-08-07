package com.abhishekns.personalhealth

import com.abhishekns.personalhealth.core.backup.BackupCategoryId
import com.abhishekns.personalhealth.core.backup.BackupPayloadDecoder
import com.abhishekns.personalhealth.core.backup.BackupPayloadMapper
import com.abhishekns.personalhealth.core.backup.BackupPayloadSemantics
import com.abhishekns.personalhealth.core.backup.BackupPayloadValidator
import com.abhishekns.personalhealth.core.backup.JsonValue
import com.abhishekns.personalhealth.core.backup.ReleasedBackupCategory
import com.abhishekns.personalhealth.core.backup.ReleasedRestoreCategory
import com.abhishekns.personalhealth.core.backup.RestoreRecordValidator
import com.abhishekns.personalhealth.core.data.RecordPayloadCodec
import com.abhishekns.personalhealth.core.model.RecordPayload
import com.abhishekns.personalhealth.core.model.RecordType
import com.abhishekns.personalhealth.core.model.RecordTime
import com.abhishekns.personalhealth.core.model.SchemaVersion
import com.abhishekns.personalhealth.core.model.ValidationOutcome
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigDecimal
import java.math.RoundingMode

enum class HydrationVolumeUnit {
    MILLILITER,
    US_FLUID_OUNCE,
}

data class HydrationPayload(
    val volumeMicroliters: Long,
    val estimated: Boolean,
    val note: String?,
) : RecordPayload {
    init {
        require(volumeMicroliters in MIN_VOLUME_MICROLITERS..MAX_VOLUME_MICROLITERS)
        require(note == null || (note.isNotBlank() && note.codePointCount(0, note.length) <= MAX_NOTE_CODE_POINTS))
    }
}

sealed interface HydrationValidationError {
    data object MissingVolume : HydrationValidationError
    data object InvalidVolume : HydrationValidationError
    data object VolumeOutOfRange : HydrationValidationError
    data object NoteTooLong : HydrationValidationError
}

sealed interface HydrationPayloadValidation {
    data class Valid(
        val payload: HydrationPayload,
        val originalValue: String,
        val originalUnit: String,
    ) : HydrationPayloadValidation

    data class Invalid(val error: HydrationValidationError) : HydrationPayloadValidation
}

object HydrationRules {
    fun validate(
        decimalInput: String,
        unit: HydrationVolumeUnit,
        noteInput: String,
        decimalSeparator: Char,
    ): HydrationPayloadValidation {
        val normalized = decimalInput.trim().replace(decimalSeparator, '.')
        if (normalized.isEmpty()) return HydrationPayloadValidation.Invalid(HydrationValidationError.MissingVolume)
        if (!DECIMAL_PATTERN.matches(normalized)) {
            return HydrationPayloadValidation.Invalid(HydrationValidationError.InvalidVolume)
        }
        val value = try {
            BigDecimal(normalized)
        } catch (_: NumberFormatException) {
            return HydrationPayloadValidation.Invalid(HydrationValidationError.InvalidVolume)
        }
        if (value.signum() <= 0) {
            return HydrationPayloadValidation.Invalid(HydrationValidationError.VolumeOutOfRange)
        }
        val multiplier = when (unit) {
            HydrationVolumeUnit.MILLILITER -> MICROLITERS_PER_MILLILITER
            HydrationVolumeUnit.US_FLUID_OUNCE -> MICROLITERS_PER_US_FLUID_OUNCE
        }
        val canonical = try {
            value.multiply(multiplier).setScale(0, RoundingMode.HALF_UP).longValueExact()
        } catch (_: ArithmeticException) {
            return HydrationPayloadValidation.Invalid(HydrationValidationError.VolumeOutOfRange)
        }
        if (canonical !in MIN_VOLUME_MICROLITERS..MAX_VOLUME_MICROLITERS) {
            return HydrationPayloadValidation.Invalid(HydrationValidationError.VolumeOutOfRange)
        }
        val note = noteInput.trim().ifEmpty { null }
        if (note != null && note.codePointCount(0, note.length) > MAX_NOTE_CODE_POINTS) {
            return HydrationPayloadValidation.Invalid(HydrationValidationError.NoteTooLong)
        }
        return HydrationPayloadValidation.Valid(
            payload = HydrationPayload(canonical, estimated = false, note = note),
            originalValue = normalized,
            originalUnit = when (unit) {
                HydrationVolumeUnit.MILLILITER -> "mL"
                HydrationVolumeUnit.US_FLUID_OUNCE -> "US fl oz"
            },
        )
    }

    private val DECIMAL_PATTERN = Regex("(?:0|[1-9][0-9]*)(?:\\.[0-9]{1,10})?")
    private val MICROLITERS_PER_MILLILITER = BigDecimal("1000")
    private val MICROLITERS_PER_US_FLUID_OUNCE = BigDecimal("29573.5295625")
}

object HydrationPayloadCodec : RecordPayloadCodec<HydrationPayload> {
    override fun encode(payload: HydrationPayload): ByteArray =
        ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(CODEC_VERSION)
                output.writeLong(payload.volumeMicroliters)
                output.writeBoolean(payload.estimated)
                output.writeBoolean(payload.note != null)
                payload.note?.let(output::writeUTF)
            }
            bytes.toByteArray()
        }

    override fun decode(bytes: ByteArray): HydrationPayload =
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == CODEC_VERSION) { "Unsupported hydration payload version" }
            val payload = HydrationPayload(
                volumeMicroliters = input.readLong(),
                estimated = input.readBoolean(),
                note = if (input.readBoolean()) input.readUTF() else null,
            )
            require(input.read() == -1) { "Trailing hydration payload bytes" }
            payload
        }

    private const val CODEC_VERSION = 1
}

object HydrationBackupContract {
    val categoryId = BackupCategoryId("hydration")
    val recordType = RecordType.parse("hydration").valid()
    val schemaVersion = SchemaVersion.of(1).valid()

    private val validator = BackupPayloadValidator { payload ->
        require(payload.fields.keys == setOf("estimated", "note", "volumeMicroliters")) {
            "Hydration payload fields do not match the released schema"
        }
        val volume = (payload.fields["volumeMicroliters"] as? JsonValue.NumberValue)
            ?.value?.toLongOrNull()
            ?: error("Hydration canonical volume must be an integer")
        require(volume in MIN_VOLUME_MICROLITERS..MAX_VOLUME_MICROLITERS) {
            "Hydration canonical volume is outside the released range"
        }
        require(payload.fields["estimated"] is JsonValue.BooleanValue) {
            "Hydration estimate marker must be boolean"
        }
        when (val note = payload.fields["note"]) {
            JsonValue.NullValue -> Unit
            is JsonValue.StringValue -> require(
                note.value.isNotBlank() &&
                    note.value.codePointCount(0, note.value.length) <= MAX_NOTE_CODE_POINTS,
            ) {
                "Hydration note is outside the released range"
            }
            else -> error("Hydration note must be text or null")
        }
    }

    val released = ReleasedBackupCategory(
        id = categoryId,
        recordType = recordType,
        schemaVersion = schemaVersion,
        payloadValidator = validator,
    )

    val mapper = BackupPayloadMapper<HydrationPayload> { payload ->
        JsonValue.ObjectValue(
            mapOf(
                "estimated" to JsonValue.BooleanValue(payload.estimated),
                "note" to (payload.note?.let(JsonValue::StringValue) ?: JsonValue.NullValue),
                "volumeMicroliters" to JsonValue.NumberValue(payload.volumeMicroliters.toString()),
            ),
        )
    }

    val restore = ReleasedRestoreCategory(
        category = released,
        payloadDecoder = BackupPayloadDecoder { payload ->
            validator.validate(payload)
            HydrationPayload(
                volumeMicroliters = (payload.fields.getValue("volumeMicroliters") as JsonValue.NumberValue)
                    .value.toLong(),
                estimated = (payload.fields.getValue("estimated") as JsonValue.BooleanValue).value,
                note = (payload.fields.getValue("note") as? JsonValue.StringValue)?.value,
            )
        },
        payloadSemantics = BackupPayloadSemantics { local, incoming -> local == incoming },
        recordValidator = RestoreRecordValidator { record ->
            require(record.eventTime is RecordTime.OffsetDateTimeValue) {
                "Hydration occurrence time must retain an offset"
            }
            require(record.eventTime.precision == com.abhishekns.personalhealth.core.model.TimePrecision.MINUTE) {
                "Hydration occurrence time must use minute precision"
            }
            record.revisions.forEach { revision ->
                val provenance = revision.provenance
                require(provenance.originType == com.abhishekns.personalhealth.core.model.OriginType.MANUAL) {
                    "Hydration provenance must remain manual"
                }
                require(
                    provenance.acquisitionHistory.firstOrNull()?.method ==
                        com.abhishekns.personalhealth.core.model.AcquisitionMethod.MANUAL_ENTRY,
                ) {
                    "Hydration provenance must begin with manual entry"
                }
                val unit = (provenance.originalRepresentation?.unit as? com.abhishekns.personalhealth.core.model.SourceText.Known)
                    ?.value
                require(unit == "mL" || unit == "US fl oz") {
                    "Hydration original unit is not released"
                }
            }
        },
    )
}

const val MIN_VOLUME_MICROLITERS = 1_000L
const val MAX_VOLUME_MICROLITERS = 10_000_000L
const val MAX_NOTE_CODE_POINTS = 120

private fun <T, E> ValidationOutcome<T, E>.valid(): T =
    (this as? ValidationOutcome.Valid)?.value ?: error("Invalid released hydration constant")
