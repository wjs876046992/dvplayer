package com.dvplayer.core.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacySourceRecordAccessTest {

    @Test
    fun unsupportedVersionPasswordlessRecordCannotEnterWithoutPassword() {
        val record = PrivacySourceRecord.parseOrCorrupted(
            """{"v":2,"hasPassword":false,"salt":"","iterations":1000,"hash":""}""",
        )
        assertFalse(record.isWellFormed)
        assertFalse(record.canEnterWithoutPassword)
        assertFalse(record.verify(""))
    }

    @Test
    fun explicitWellFormedV1PasswordlessRecordCanEnterWithoutPassword() {
        val record = PrivacySourceRecord.passwordless()
        assertTrue(record.isWellFormed)
        assertTrue(record.canEnterWithoutPassword)
        assertTrue(record.verify(""))
    }

    @Test
    fun passwordProtectedRecordCannotEnterWithoutPassword() {
        val record = PrivacySourceRecord.passwordProtected("pw", iterations = 1_000)
        assertTrue(record.isWellFormed)
        assertFalse(record.canEnterWithoutPassword)
        assertFalse(record.verify(""))
    }
}
