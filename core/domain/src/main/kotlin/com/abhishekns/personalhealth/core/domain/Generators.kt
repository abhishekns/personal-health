package com.abhishekns.personalhealth.core.domain

import com.abhishekns.personalhealth.core.model.RecordId
import com.abhishekns.personalhealth.core.model.RevisionId

fun interface RecordIdGenerator {
    fun generate(): RecordId
}

fun interface RevisionIdGenerator {
    fun generate(): RevisionId
}

object RandomRecordIdGenerator : RecordIdGenerator {
    override fun generate(): RecordId = RecordId.random()
}

object RandomRevisionIdGenerator : RevisionIdGenerator {
    override fun generate(): RevisionId = RevisionId.random()
}
