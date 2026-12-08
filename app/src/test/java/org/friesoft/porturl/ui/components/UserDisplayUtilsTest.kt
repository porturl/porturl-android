package org.friesoft.porturl.ui.components

import org.friesoft.porturl.client.model.User
import org.junit.Assert.assertEquals
import org.junit.Test

class UserDisplayUtilsTest {

    @Test
    fun fullName_combinesFirstAndLastName() {
        val user = User(username = "jdoe", firstName = "Jane", lastName = "Doe")
        assertEquals("Jane Doe", user.fullName())
        assertEquals("Jane Doe", user.displayName())
        assertEquals("JD", user.initials())
    }

    @Test
    fun displayName_fallsBackToUsernameWhenNamesBlank() {
        val user = User(username = "jdoe", email = "jane@example.com", firstName = " ", lastName = null)
        assertEquals("", user.fullName())
        assertEquals("jdoe", user.displayName())
        assertEquals("J", user.initials())
    }

    @Test
    fun fullName_handlesSingleName() {
        val user = User(username = "ada", firstName = "Ada", lastName = null)
        assertEquals("Ada", user.fullName())
        assertEquals("Ada", user.displayName())
        assertEquals("A", user.initials())
    }
}
