package com.dvplayer.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyPasswordHasherTest {

    private val salt = "00112233445566778899aabbccddeeff"

    @Test
    fun generatedSaltIsSixteenBytesHexAndUnique() {
        val first = PrivacyPasswordHasher.generateSalt()
        val second = PrivacyPasswordHasher.generateSalt()
        assertEquals(32, first.length)
        assertTrue(PrivacyPasswordHasher.fromHex(first)?.size == 16)
        assertNotEquals(first, second)
    }

    @Test
    fun hashIsDeterministicAndHexLengthSixtyFour() {
        val a = PrivacyPasswordHasher.hash("s3cret", salt, iterations = 100)
        val b = PrivacyPasswordHasher.hash("s3cret", salt, iterations = 100)
        assertEquals(64, a.length)
        assertEquals(a, b)
        assertTrue(a.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun differentSaltOrRoundsProducesDifferentHash() {
        val base = PrivacyPasswordHasher.hash("s3cret", salt, iterations = 100)
        val otherSalt = PrivacyPasswordHasher.generateSalt()
        assertNotEquals(base, PrivacyPasswordHasher.hash("s3cret", otherSalt, iterations = 100))
        assertNotEquals(base, PrivacyPasswordHasher.hash("s3cret", salt, iterations = 101))
    }

    @Test
    fun emptyPasswordIsHashedAsOrdinaryString() {
        val h = PrivacyPasswordHasher.hash("", salt, iterations = 10)
        assertEquals(64, h.length)
        assertTrue(PrivacyPasswordHasher.verify("", salt, 10, h))
        assertFalse(PrivacyPasswordHasher.verify(" ", salt, 10, h))
    }

    @Test
    fun verifyMatchesExactPasswordWithoutTrimOrCaseFolding() {
        val hash = PrivacyPasswordHasher.hash("PaSs ", salt, iterations = 50)
        assertTrue(PrivacyPasswordHasher.verify("PaSs ", salt, 50, hash))
        assertFalse(PrivacyPasswordHasher.verify("PaSs", salt, 50, hash))
        assertFalse(PrivacyPasswordHasher.verify("pass ", salt, 50, hash))
        assertFalse(PrivacyPasswordHasher.verify("PaSs  ", salt, 50, hash))
        assertFalse(PrivacyPasswordHasher.verify("PaSs ", "ffeeddccbbaa99887766554433221100", 50, hash))
        assertFalse(PrivacyPasswordHasher.verify("PaSs ", salt, 50, "zz"))
    }

    @Test
    fun hexCodecRoundTripsAndRejectsMalformedInput() {
        val bytes = byteArrayOf(0, 1, 15, 16, 127, -128, -1)
        assertEquals(bytes.toList(), PrivacyPasswordHasher.fromHex(PrivacyPasswordHasher.toHex(bytes))?.toList())
        assertNull(PrivacyPasswordHasher.fromHex("abc"))
        assertNull(PrivacyPasswordHasher.fromHex("gg"))
    }
}
