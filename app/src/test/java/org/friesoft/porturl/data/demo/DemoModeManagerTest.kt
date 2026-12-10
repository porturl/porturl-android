package org.friesoft.porturl.data.demo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoModeManagerTest {

    @Test
    fun `lifecycle transitions update state flows cleanly`() {
        val manager = DemoModeManager()
        assertFalse(manager.isDemoMode.value)
        assertEquals(DemoPersona.ADMIN, manager.persona.value)
        assertEquals(0L, manager.dataRevision.value)

        manager.enterDemoMode()
        assertTrue(manager.isDemoMode.value)
        assertEquals(DemoPersona.ADMIN, manager.persona.value)
        assertEquals(1L, manager.dataRevision.value)

        manager.switchPersona(DemoPersona.STANDARD_USER)
        assertEquals(DemoPersona.STANDARD_USER, manager.persona.value)

        manager.notifyDataReset()
        assertEquals(2L, manager.dataRevision.value)

        manager.exitDemoMode()
        assertFalse(manager.isDemoMode.value)
        assertEquals(DemoPersona.ADMIN, manager.persona.value)
        assertEquals(3L, manager.dataRevision.value)
    }

    @Test
    fun `switchPersona is ignored when demo mode is inactive`() {
        val manager = DemoModeManager()
        manager.switchPersona(DemoPersona.STANDARD_USER)
        assertEquals(DemoPersona.ADMIN, manager.persona.value)
    }
}
