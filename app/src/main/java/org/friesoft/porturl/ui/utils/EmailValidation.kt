package org.friesoft.porturl.ui.utils

private const val MAX_EMAIL_BYTES = 254
private const val MAX_LOCAL_PART_BYTES = 64

/**
 * Basic email syntax check, aligned with the backend and web client validation.
 * Rejects control characters (including NUL), Unicode whitespace, empty domain labels,
 * and invalid dot placement, and enforces RFC 5321 UTF-8 byte limits while preserving
 * valid quoted local parts with spaces and escaped characters.
 */
fun isValidEmail(value: String): Boolean {
    val email = value.trim()
    if (email.isEmpty() || email.toByteArray(Charsets.UTF_8).size > MAX_EMAIL_BYTES) {
        return false
    }
    val atIndex = email.lastIndexOf('@')
    if (atIndex <= 0 || atIndex == email.length - 1) {
        return false
    }
    val local = email.substring(0, atIndex)
    if (local.toByteArray(Charsets.UTF_8).size > MAX_LOCAL_PART_BYTES) {
        return false
    }
    return isValidLocalPart(local) &&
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
    if (local.startsWith('.') || local.endsWith('.')) {
        return false
    }
    var previousDot = false
    for (c in local) {
        if (c.code <= 0x20 || c.code == 0x7F || c.isWhitespace() || c == '@' || c == '"') {
            return false
        }
        if (c == '.') {
            if (previousDot) return false
            previousDot = true
        } else {
            previousDot = false
        }
    }
    return true
}

private fun isValidDomain(domain: String): Boolean {
    if (domain.startsWith('.') || domain.endsWith('.')) {
        return false
    }
    var hasDot = false
    var previousDot = false
    for (c in domain) {
        if (c.code <= 0x20 || c.code == 0x7F || c.isWhitespace() || c == '@') {
            return false
        }
        if (c == '.') {
            if (previousDot) return false
            hasDot = true
            previousDot = true
        } else {
            previousDot = false
        }
    }
    return hasDot
}
