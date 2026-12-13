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
        assertTrue(isValidEmail("alice.smith@sub.example.com"))
        assertTrue(isValidEmail("müller@bücher.example"))
        assertTrue(isValidEmail("\"alice smith\"@example.com"))
        assertTrue(isValidEmail("\"alice \\\"the\\\" smith\"@example.com"))
    }

    @Test
    fun rejectsMissingInvalidOrControlCharEmail() {
        assertFalse(isValidEmail(""))
        assertFalse(isValidEmail("   "))
        assertFalse(isValidEmail("alice"))
        assertFalse(isValidEmail("@example.com"))
        assertFalse(isValidEmail("alice@"))
        assertFalse(isValidEmail("alice@example"))
        assertFalse(isValidEmail("alice@.example.com"))
        assertFalse(isValidEmail("alice@example.com."))
        assertFalse(isValidEmail("alice@example..com"))
        assertFalse(isValidEmail(".alice@example.com"))
        assertFalse(isValidEmail("alice.@example.com"))
        assertFalse(isValidEmail("al..ice@example.com"))
        assertFalse(isValidEmail("alice@exam ple.com"))
        assertFalse(isValidEmail("alice@exam\u00A0ple.com"))
        assertFalse(isValidEmail("ali ce@example.com"))
        assertFalse(isValidEmail("\"\"@example.com"))
        assertFalse(isValidEmail("\"unterminated@example.com"))
        assertFalse(isValidEmail("\"a\"b\"@example.com"))
        assertFalse(isValidEmail("\"a\\@example.com"))
        assertFalse(isValidEmail("\"a\u0000b\"@example.com"))
        assertFalse(isValidEmail("\"a\\\u0000\"@example.com"))
        assertFalse(isValidEmail("\"a\tb\"@example.com"))
        assertFalse(isValidEmail("\"a\u007Fb\"@example.com"))
        assertFalse(isValidEmail("a".repeat(65) + "@example.com"))
        assertFalse(isValidEmail("ü".repeat(33) + "@example.com"))
        assertFalse(isValidEmail("a@" + "b".repeat(250) + ".com"))
    }
}
