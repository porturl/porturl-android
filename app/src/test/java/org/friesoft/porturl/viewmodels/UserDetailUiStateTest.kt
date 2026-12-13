package org.friesoft.porturl.viewmodels

import org.friesoft.porturl.client.model.User
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDetailUiStateTest {

    @Test
    fun `isSendingPasswordEmail is scoped to the currently displayed user`() {
        val userA = User(id = 1L, username = "alice", email = "alice@example.com")
        val userB = User(id = 2L, username = "bob", email = "bob@example.com")

        val sendingA = UserDetailViewModel.UiState(
            user = userA,
            sendingPasswordEmailUserIds = setOf(1L)
        )
        assertTrue(sendingA.isSendingPasswordEmail)

        val switchedToB = sendingA.copy(user = userB)
        assertFalse(switchedToB.isSendingPasswordEmail)

        val sendingBoth = switchedToB.copy(sendingPasswordEmailUserIds = setOf(1L, 2L))
        assertTrue(sendingBoth.isSendingPasswordEmail)

        val aFinishedWhileBPending = sendingBoth.copy(sendingPasswordEmailUserIds = setOf(2L))
        assertTrue(aFinishedWhileBPending.isSendingPasswordEmail)

        val noUserLoaded = aFinishedWhileBPending.copy(user = null)
        assertFalse(noUserLoaded.isSendingPasswordEmail)
    }
}
