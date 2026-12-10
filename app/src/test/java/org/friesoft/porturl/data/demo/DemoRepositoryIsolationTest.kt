package org.friesoft.porturl.data.demo

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.friesoft.porturl.client.api.AdminApi
import org.friesoft.porturl.client.api.BrandingApi
import org.friesoft.porturl.client.model.Branding
import org.friesoft.porturl.client.model.BrandingUpdateRequest
import org.friesoft.porturl.client.model.ExportData
import org.friesoft.porturl.client.model.KeycloakClientDto
import org.friesoft.porturl.data.network.BackendProbeResult
import org.friesoft.porturl.data.repository.BrandingRepository
import org.friesoft.porturl.data.repository.ConfigRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import retrofit2.Retrofit

class DemoRepositoryIsolationTest {

    @Test
    fun `BrandingRepository discards stale response when mode changes mid-flight and clears cleanly`() = runBlocking {
        val manager = DemoModeManager()
        val switchingApi = object : BrandingApi {
            override suspend fun getBranding(): Response<Branding> {
                // Simulate user entering Demo Mode while real request is in flight
                manager.enterDemoMode(DemoPersona.ADMIN)
                return Response.success(Branding(name = "Stale Real Server"))
            }
        }
        val unusedAdminApi = object : AdminApi {
            override suspend fun exportData(): Response<ExportData> = Response.success(ExportData())
            override suspend fun importData(exportData: ExportData): Response<Unit> = Response.success(Unit)
            override suspend fun listRealms(): Response<List<String>> = Response.success(emptyList())
            override suspend fun resetBranding(): Response<Branding> = Response.success(Branding(name = "Reset"))
            override suspend fun saveLayoutAsGlobalDefault(): Response<Unit> = Response.success(Unit)
            override suspend fun scanRealmClients(realm: String): Response<List<KeycloakClientDto>> = Response.success(emptyList())
            override suspend fun updateBranding(brandingUpdateRequest: BrandingUpdateRequest): Response<Branding> =
                Response.success(Branding(name = "Updated"))
        }

        val repo = BrandingRepository(switchingApi, unusedAdminApi, manager)
        repo.refreshBranding()
        assertNull("Stale real-mode response must be discarded after switching to Demo Mode", repo.branding.value)

        // Matching mode stores branding cleanly, and clearBranding() wipes it
        val stableApi = object : BrandingApi {
            override suspend fun getBranding(): Response<Branding> = Response.success(Branding(name = "PortUrl Demo"))
        }
        val demoRepo = BrandingRepository(stableApi, unusedAdminApi, manager)
        assertEquals("PortUrl Demo", demoRepo.refreshBranding()?.name)
        assertEquals("PortUrl Demo", demoRepo.branding.value?.name)

        demoRepo.clearBranding()
        assertNull(demoRepo.branding.value)
    }

    @Test
    fun `ConfigRepository returns local demo AppConfig and successful probe in Demo Mode`() = runBlocking {
        val manager = DemoModeManager()
        manager.enterDemoMode(DemoPersona.ADMIN)
        val store = DemoBackendStore(manager, DemoImageStore())
        val dummyRetrofit = Retrofit.Builder().baseUrl("https://localhost/").build()
        val repo = ConfigRepository(dummyRetrofit, OkHttpClient(), Json { ignoreUnknownKeys = true }, manager, store)

        val config = repo.getAppConfig()
        assertEquals(DemoModeManager.DEMO_ISSUER_URI, config.auth.issuerUri)
        assertEquals(DemoModeManager.DEMO_VERSION, config.build?.version)

        val probe = repo.probeBackend("https://anything.invalid")
        assertTrue(probe is BackendProbeResult.Success)
        assertEquals(DemoModeManager.DEMO_VERSION, (probe as BackendProbeResult.Success).config.build?.version)
    }
}
