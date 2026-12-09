package org.friesoft.porturl.data.repository

import org.friesoft.porturl.client.model.Branding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandingMappingTest {

    @Test
    fun `Branding toBrandingInfo maps all branding fields`() {
        val model = Branding(
            name = "friehome",
            logo = "logo.svg",
            logoUrl = "https://backend.example.com/api/images/logo.svg",
            customized = true,
            defaultName = "porturl",
            colorSource = Branding.ColorSource.PREDEFINED,
            predefinedPalette = "Ocean",
            customColor = null,
            allowUserColorOverride = false
        )

        val info = model.toBrandingInfo()

        assertEquals("friehome", info.name)
        assertEquals("logo.svg", info.logo)
        assertEquals("https://backend.example.com/api/images/logo.svg", info.logoUrl)
        assertEquals("predefined", info.colorSource)
        assertEquals("Ocean", info.predefinedPalette)
        assertNull(info.customColor)
        assertFalse(info.allowUserColorOverride)
        assertTrue(info.hasColorScheme)
        assertTrue(info.locksUserColorOverride)
    }

    @Test
    fun `Branding toBrandingInfo defaults allowUserColorOverride to true when null`() {
        val model = Branding(
            name = "porturl",
            allowUserColorOverride = null
        )

        val info = model.toBrandingInfo()

        assertEquals("porturl", info.name)
        assertTrue(info.allowUserColorOverride)
        assertFalse(info.hasColorScheme)
        assertFalse(info.locksUserColorOverride)
    }
}
