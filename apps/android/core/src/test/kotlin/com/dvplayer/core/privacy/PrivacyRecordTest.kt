package com.dvplayer.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyRecordTest {

    @Test
    fun passwordlessRecordRoundTripsWithExplicitMarkerAndVerifies() {
        val record = PrivacySourceRecord.passwordless()
        assertEquals(1, record.v)
        assertFalse(record.hasPassword)
        assertTrue(record.isWellFormed)
        assertTrue(record.verify("any-password"))

        val json = PrivacySourceRecord.toJson(record)
        assertTrue(json.contains("\"v\":1"))
        assertTrue(json.contains("\"hasPassword\":false"))
        assertEquals(record, PrivacySourceRecord.fromJson(json))
    }

    @Test
    fun passwordProtectedRecordVerifiesExactString() {
        val record = PrivacySourceRecord.passwordProtected(" correct ", iterations = 1_000)
        assertEquals(1, record.v)
        assertTrue(record.hasPassword)
        assertTrue(record.isWellFormed)
        assertEquals(32, record.salt.length)
        assertEquals(64, record.hash.length)
        assertEquals(record, PrivacySourceRecord.fromJson(PrivacySourceRecord.toJson(record)))

        assertTrue(record.verify(" correct "))
        assertFalse(record.verify("correct"))
        assertFalse(record.verify(" correct"))
        assertFalse(record.verify(" CORRECT "))
        assertFalse(record.verify("x".repeat(257)))
    }

    @Test
    fun syntacticallyBrokenOrMissingFieldJsonDecodesToProtectedCorruptedRecord() {
        for (raw in listOf("not json", "{", "{}", "{\"hasPassword\":false}", "{\"v\":1}")) {
            val record = PrivacySourceRecord.parseOrCorrupted(raw)
            assertTrue(record.hasPassword)
            assertFalse(record.isWellFormed)
            assertFalse(record.verify(""))
            assertFalse(record.verify("anything"))
        }
        assertNull(PrivacySourceRecord.fromJson("{broken"))
    }

    @Test
    fun semanticallyInvalidProtectedFieldsNeverVerify() {
        val salt = PrivacyPasswordHasher.generateSalt()
        val hash = PrivacyPasswordHasher.hash("right-password", salt, iterations = 1_000)
        val cases = listOf(
            """{"v":1,"hasPassword":true,"salt":"$salt","iterations":1000,"hash":""}""",
            """{"v":1,"hasPassword":true,"salt":"not-hex","iterations":1000,"hash":"$hash"}""",
            """{"v":1,"hasPassword":true,"salt":"abcd","iterations":1000,"hash":"$hash"}""",
            """{"v":1,"hasPassword":true,"salt":"$salt","iterations":0,"hash":"$hash"}""",
            """{"v":1,"hasPassword":true,"salt":"$salt","iterations":999,"hash":"$hash"}""",
            """{"v":1,"hasPassword":true,"salt":"$salt","iterations":2000000,"hash":"$hash"}""",
            """{"v":1,"hasPassword":true,"salt":"$salt","hash":"$hash"}""",
        )
        for (raw in cases) {
            val record = PrivacySourceRecord.parseOrCorrupted(raw)
            assertTrue("corrupted record must still claim password protection: $raw", record.hasPassword)
            assertFalse("record must not be well formed: $raw", record.isWellFormed)
            assertFalse("must never verify: $raw", record.verify("right-password"))
        }
    }

    @Test
    fun unsupportedVersionNeverVerifiesEvenWithPasswordlessFlag() {
        val record = PrivacySourceRecord.parseOrCorrupted(
            """{"v":2,"hasPassword":false,"salt":"","iterations":1000,"hash":""}""",
        )
        assertFalse(record.isWellFormed)
        assertFalse(record.verify("anything"))
    }

    @Test
    fun corruptedSentinelIsProtectedAndStable() {
        val corrupted = PrivacySourceRecord.corrupted()
        assertTrue(corrupted.hasPassword)
        assertFalse(corrupted.isWellFormed)
        assertNotNull(PrivacySourceRecord.fromJson(PrivacySourceRecord.toJson(corrupted)))
        assertFalse(corrupted.verify("password"))
    }
}
