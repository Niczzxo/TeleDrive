package app.telecloud.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test fun newerByCode() { assertTrue(isNewer("0.4.3", 9, "0.4.2", 8)) }
    @Test fun equalNotNewer() { assertFalse(isNewer("0.4.3", 9, "0.4.3", 9)) }
    @Test fun olderNotNewer() { assertFalse(isNewer("0.4.2", 8, "0.4.3", 9)) }
    @Test fun newerByNameWhenNoCode() { assertTrue(isNewer("0.5.0", 0, "0.4.9", 0)) }
    @Test fun equalNameNotNewer() { assertFalse(isNewer("v0.4.3", 0, "0.4.3", 0)) }
    @Test fun parseParts() { assertEquals(listOf(0, 4, 3), parseVersionParts("v0.4.3")) }
}
