package org.friesoft.porturl.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.friesoft.porturl.client.api.AdminApi
import org.friesoft.porturl.client.api.BrandingApi
import org.friesoft.porturl.client.model.Branding
import org.friesoft.porturl.client.model.BrandingUpdateRequest
import org.friesoft.porturl.data.demo.DemoModeManager
import javax.inject.Inject
import javax.inject.Singleton

fun Branding.toBrandingInfo(): BrandingInfo = BrandingInfo(
    name = name,
    logo = logo,
    logoUrl = logoUrl,
    colorSource = colorSource?.value,
    predefinedPalette = predefinedPalette,
    customColor = customColor,
    allowUserColorOverride = allowUserColorOverride ?: true
)

@Singleton
class BrandingRepository @Inject constructor(
    private val brandingApi: BrandingApi,
    private val adminApi: AdminApi,
    private val demoModeManager: DemoModeManager
) {
    private val _branding = MutableStateFlow<Branding?>(null)
    val branding: StateFlow<Branding?> = _branding.asStateFlow()

    suspend fun refreshBranding(): Branding? {
        val startedInDemo = demoModeManager.isDemoMode.value
        val response = brandingApi.getBranding()
        if (demoModeManager.isDemoMode.value != startedInDemo) {
            return _branding.value
        }
        if (response.isSuccessful) {
            val body = response.body()
            if (body != null) {
                _branding.value = body
            }
            return body
        }
        return _branding.value
    }

    fun seedFromAppConfig(info: BrandingInfo?) {
        if (info == null || _branding.value != null) return
        val colorSourceEnum = info.colorSource?.let { raw ->
            Branding.ColorSource.entries.firstOrNull { it.value.equals(raw, ignoreCase = true) }
        }
        _branding.value = Branding(
            name = info.name,
            logo = info.logo,
            logoUrl = info.logoUrl,
            customized = false,
            defaultName = info.name ?: "porturl",
            colorSource = colorSourceEnum,
            predefinedPalette = info.predefinedPalette,
            customColor = info.customColor,
            allowUserColorOverride = info.allowUserColorOverride
        )
    }

    suspend fun updateBranding(request: BrandingUpdateRequest): Branding {
        val response = adminApi.updateBranding(request)
        if (response.isSuccessful) {
            val updated = response.body() ?: throw Exception("Empty response body")
            _branding.value = updated
            return updated
        } else {
            throw Exception("Failed to update branding: ${response.code()}")
        }
    }

    suspend fun resetBranding(): Branding {
        val response = adminApi.resetBranding()
        if (response.isSuccessful) {
            val updated = response.body() ?: throw Exception("Empty response body")
            _branding.value = updated
            return updated
        } else {
            throw Exception("Failed to reset branding: ${response.code()}")
        }
    }

    fun clearBranding() {
        _branding.value = null
    }
}
