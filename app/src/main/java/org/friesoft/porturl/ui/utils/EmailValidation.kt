package org.friesoft.porturl.ui.utils

private val EMAIL_PATTERN = Regex("^(?:\"(?:[^\"\\\\\\r\\n]|\\\\.)+\"|[^\\s@\"]+)@[^\\s@]+\\.[^\\s@]+$")

/**
 * Basic email syntax check, aligned with the backend and web client validation.
 * An email is mandatory for users so they can receive the Keycloak password email.
 */
fun isValidEmail(value: String): Boolean = EMAIL_PATTERN.matches(value.trim())
