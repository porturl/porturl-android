package org.friesoft.porturl.ui.utils

private const val MAX_EMAIL_LENGTH = 254
private const val MAX_LOCAL_PART_LENGTH = 64

/**
 * Basic email syntax check, aligned with the backend and web client validation.
 * Rejects control characters (including NUL) and enforces RFC 5321 length limits
 * while preserving valid quoted local parts with spaces and escaped characters.
 */
fun isValidEmail(value: String): Boolean {
    val email = value.trim()
    if (email.isEmpty() || email.length > MAX_EMAIL_LENGTH) {
        return false
    }
    val atIndex = email.lastIndexOf('@')
    if (atIndex <= 0 || atIndex > MAX_LOCAL_PART_LENGTH || atIndex == email.length - 1) {
        return false
    }
    return isValidLocalPart(email.substring(0, atIndex)) &&
        isValidDomain(email.substring(atIndex + 1))
}

private fun isValidLocalPart(local: String): Boolean {
    if (local.startsWith('"')) {
        if (local.length < 3 || !local.endsWith('"')) {
            return false
        }
        var i = 1
        while (i < local.length - 1) {
            val c = local[i]
            if (c.code < 0x20 || c.code == 0x7F) {
                return false
            }
            if (c == '\\') {
                if (i + 1 >= local.length - 1) {
                    return false
                }
                i++
                val escaped = local[i]
                if (escaped.code < 0x20 || escaped.code == 0x7F) {
                    return false
                }
            } else if (c == '"') {
                return false
            }
            i++
        }
        return true
    }
    return local.all { c -> c.code > 0x20 && c.code != 0x7F && c != '@' && c != '"' }
}

private fun isValidDomain(domain: String): Boolean {
    val dotIndex = domain.indexOf('.')
    if (dotIndex <= 0 || dotIndex == domain.length - 1 || domain.endsWith('.')) {
        return false
    }
    return domain.all { c -> c.code > 0x20 && c.code != 0x7F && c != '@' }
}
