package org.friesoft.porturl.data.repository

import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.http.GET
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

// Data class to parse the JSON response from /actuator/info
@Serializable
data class AppConfig(
    @SerialName("auth") val auth: AuthInfo,
    @SerialName("build") val build: BuildInfo? = null,
    @SerialName("telemetry") val telemetry: TelemetryInfo? = null,
    @SerialName("branding") val branding: BrandingInfo? = null
)

@Serializable
data class BrandingInfo(
    @SerialName("name") val name: String? = null,
    @SerialName("logo") val logo: String? = null,
    @SerialName("logoUrl") val logoUrl: String? = null,
    @SerialName("colorSource") val colorSource: String? = null,
    @SerialName("predefinedPalette") val predefinedPalette: String? = null,
    @SerialName("customColor") val customColor: String? = null,
    @SerialName("allowUserColorOverride") val allowUserColorOverride: Boolean = true
) {
    val hasColorScheme: Boolean
        get() = colorSource.equals("predefined", ignoreCase = true) ||
            colorSource.equals("custom", ignoreCase = true)

    val locksUserColorOverride: Boolean
        get() = hasColorScheme && !allowUserColorOverride
}

@Serializable
data class AuthInfo(
    @SerialName("issuer-uri") val issuerUri: String
)

@Serializable
data class BuildInfo(
    @SerialName("version") val version: String
)

@Serializable
data class TelemetryInfo(
    @SerialName("enabled") val enabled: Boolean = false,
    @SerialName("healthy") val healthy: Boolean = false
)

// A simple interface for the config service
interface ConfigService {
    @GET("actuator/info")
    suspend fun getAppConfig(): AppConfig

    @GET
    suspend fun getAppConfigAtUrl(@retrofit2.http.Url fullUrl: String): AppConfig
}

@Singleton
class ConfigRepository @Inject constructor(
    // It's important this Retrofit instance does NOT have the AuthInterceptor
    @param:Named("unauthenticated_retrofit") private val retrofit: Retrofit,
    @param:Named("probe_client") private val probeOkHttpClient: OkHttpClient,
    private val json: Json,
    private val demoModeManager: org.friesoft.porturl.data.demo.DemoModeManager,
    private val demoBackendStore: org.friesoft.porturl.data.demo.DemoBackendStore
) {
    // Lazy create the service
    private val configService: ConfigService by lazy {
        retrofit.create(ConfigService::class.java)
    }

    suspend fun getAppConfig(): AppConfig {
        if (demoModeManager.isDemoMode.value) {
            return demoBackendStore.getAppConfigSnapshot()
        }
        return configService.getAppConfig()
    }

    suspend fun getIssuerUri(): String {
        return getAppConfig().auth.issuerUri
    }

    suspend fun getIssuerUriForBackend(backendUrl: String): String {
        if (demoModeManager.isDemoMode.value) {
            return demoBackendStore.getAppConfigSnapshot().auth.issuerUri
        }
        val normalized = org.friesoft.porturl.data.auth.RestoredSession.normalizeBackendUrl(backendUrl)
        require(normalized.isNotEmpty()) { "Backend URL must not be empty" }
        return configService.getAppConfigAtUrl("$normalized/actuator/info").auth.issuerUri
    }

    suspend fun getTelemetryStatus(): TelemetryInfo? {
        return try {
            getAppConfig().telemetry
        } catch (e: Exception) {
            Log.e("ConfigRepository", "Failed to fetch telemetry status", e)
            null
        }
    }

    /**
     * Probes the given backend URL by requesting `/actuator/info` with a short timeout,
     * returning the parsed [AppConfig] and latency or a classified failure reason.
     */
    suspend fun probeBackend(url: String): org.friesoft.porturl.data.network.BackendProbeResult {
        if (demoModeManager.isDemoMode.value) {
            return org.friesoft.porturl.data.network.BackendProbeResult.Success(
                config = demoBackendStore.getAppConfigSnapshot(),
                latencyMs = 1L
            )
        }
        val startNs = System.nanoTime()
        return try {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) {
                return org.friesoft.porturl.data.network.BackendProbeResult.Failure(
                    reason = org.friesoft.porturl.data.network.UnreachableReason.INVALID_URL,
                    detail = "Empty URL",
                    latencyMs = 0L
                )
            }
            val normalizedUrl = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
            val contentType = "application/json".toMediaType()
            val tempRetrofit = Retrofit.Builder()
                .baseUrl(normalizedUrl)
                .client(probeOkHttpClient)
                .addConverterFactory(json.asConverterFactory(contentType))
                .build()

            val tempService = tempRetrofit.create(ConfigService::class.java)
            val config = tempService.getAppConfig()
            val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)
            org.friesoft.porturl.data.network.BackendProbeResult.Success(
                config = config,
                latencyMs = latencyMs
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(0L)
            val (reason, detail) = org.friesoft.porturl.data.network.classifyProbeException(e)
            Log.w("ConfigRepository", "Probe failed for URL: $url ($reason: $detail)", e)
            org.friesoft.porturl.data.network.BackendProbeResult.Failure(
                reason = reason,
                detail = detail,
                latencyMs = latencyMs
            )
        }
    }

    /**
     * Validates a given backend URL by attempting to connect and fetch the /actuator/info endpoint.
     *
     * @param url The base URL of the backend to validate.
     * @return True if the connection is successful, false otherwise.
     */
    suspend fun validateBackendUrl(url: String): Boolean {
        return probeBackend(url) is org.friesoft.porturl.data.network.BackendProbeResult.Success
    }
}
