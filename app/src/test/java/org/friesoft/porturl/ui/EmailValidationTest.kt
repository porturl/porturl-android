package org.friesoft.porturl.ui

import org.friesoft.porturl.ui.utils.isValidEmail
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailValidationTest {

    @Test
    fun acceptsValidEmail() {
        assertTrue(isValidEmail("alice@example.com"))
        assertTrue(isValidEmail("  alice@example.com  "))
        assertTrue(isValidEmail("\"alice smith\"@example.com"))
    }

    @Test
    fun rejectsMissingOrInvalidEmail() {
        assertFalse(isValidEmail(""))
        assertFalse(isValidEmail("   "))
        assertFalse(isValidEmail("alice"))
        assertFalse(isValidEmail("alice@example"))
        assertFalse(isValidEmail("ali ce@example.com"))
        assertFalse(isValidEmail("\"\"@example.com"))
    }
}
