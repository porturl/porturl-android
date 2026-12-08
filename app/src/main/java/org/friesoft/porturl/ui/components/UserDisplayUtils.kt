package org.friesoft.porturl.ui.components

import org.friesoft.porturl.client.model.User

fun User.fullName(): String {
    return listOfNotNull(
        firstName?.trim()?.takeIf { it.isNotEmpty() },
        lastName?.trim()?.takeIf { it.isNotEmpty() }
    ).joinToString(" ")
}

fun User.displayName(): String {
    val full = fullName()
    if (full.isNotEmpty()) {
        return full
    }
    return username.trim().ifEmpty { email?.trim().orEmpty() }
}

fun User.initials(): String {
    val first = firstName?.trim()?.takeIf { it.isNotEmpty() }
    val last = lastName?.trim()?.takeIf { it.isNotEmpty() }
    if (first != null && last != null) {
        return "${first.first()}${last.first()}".uppercase()
    }
    val source = first ?: last ?: username.trim().takeIf { it.isNotEmpty() } ?: email?.trim().orEmpty()
    return source.take(1).uppercase()
}
