package com.abhishekns.personalhealth

import com.abhishekns.personalhealth.core.backup.JsonValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HydrationContractsTest {
    @Test
    fun millilitersAndUsFluidOuncesConvertToCanonicalMicroliters() {
        val milliliters = assertIs<HydrationPayloadValidation.Valid>(
            HydrationRules.validate("250.5", HydrationVolumeUnit.MILLILITER, "", '.'),
        )
        val ounces = assertIs<HydrationPayloadValidation.Valid>(
            HydrationRules.validate("1", HydrationVolumeUnit.US_FLUID_OUNCE, "", '.'),
        )

        assertEquals(250_500, milliliters.payload.volumeMicroliters)
        assertEquals(29_574, ounces.payload.volumeMicroliters)
        assertEquals("US fl oz", ounces.originalUnit)
    }

    @Test
    fun localeDecimalSeparatorAndReleasedBoundsAreEnforcedWithoutInterpretation() {
        val localized = assertIs<HydrationPayloadValidation.Valid>(
            HydrationRules.validate("1,25", HydrationVolumeUnit.MILLILITER, "", ','),
        )
        assertEquals(1_250, localized.payload.volumeMicroliters)
        assertIs<HydrationPayloadValidation.Invalid>(
            HydrationRules.validate("0", HydrationVolumeUnit.MILLILITER, "", '.'),
        )
        assertIs<HydrationPayloadValidation.Invalid>(
            HydrationRules.validate("10000.001", HydrationVolumeUnit.MILLILITER, "", '.'),
        )
        assertIs<HydrationPayloadValidation.Invalid>(
            HydrationRules.validate("250", HydrationVolumeUnit.MILLILITER, "x".repeat(121), '.'),
        )
    }

    @Test
    fun databaseCodecAndReleasedBackupContractRoundTripExactly() {
        val payload = HydrationPayload(295_735, estimated = true, note = "Sparkling water")
        assertEquals(payload, HydrationPayloadCodec.decode(HydrationPayloadCodec.encode(payload)))

        val mapped = HydrationBackupContract.mapper.map(payload)
        HydrationBackupContract.released.payloadValidator.validate(mapped)
        assertEquals(payload, HydrationBackupContract.restore.payloadDecoder.decode(mapped))
        assertTrue(
            HydrationBackupContract.restore.payloadSemantics.areEquivalent(
                payload,
                HydrationBackupContract.restore.payloadDecoder.decode(mapped),
            ),
        )
    }

    @Test
    fun releasedBackupValidatorRejectsUnknownFieldsAndInvalidCanonicalValues() {
        val invalid = JsonValue.ObjectValue(
            mapOf(
                "estimated" to JsonValue.BooleanValue(false),
                "note" to JsonValue.NullValue,
                "volumeMicroliters" to JsonValue.NumberValue("999"),
                "unexpected" to JsonValue.StringValue("not released"),
            ),
        )

        val failure = kotlin.runCatching {
            HydrationBackupContract.released.payloadValidator.validate(invalid)
        }.exceptionOrNull()
        assertIs<IllegalArgumentException>(failure)
    }
}
