package org.friesoft.porturl

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import dagger.hilt.android.HiltAndroidApp
import io.opentelemetry.android.OpenTelemetryRum
import io.opentelemetry.android.agent.OpenTelemetryRumInitializer
import io.opentelemetry.api.common.AttributeKey.stringKey
import io.opentelemetry.api.common.Attributes
import okhttp3.OkHttpClient
import org.friesoft.porturl.data.repository.SettingsRepository
import javax.inject.Inject
import javax.inject.Named
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

@HiltAndroidApp
class PortUrlApplication : Application(), ImageLoaderFactory {
    lateinit var openTelemetryRum: OpenTelemetryRum

    private val telemetryInitialized = java.util.concurrent.atomic.AtomicBoolean(false)

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    @Named("unauthenticated_client")
    lateinit var okHttpClient: OkHttpClient

    override fun onCreate() {
        super.onCreate()
        // Telemetry initialization is deferred to MainActivity.onCreate() via
        // ensureTelemetryInitialized() so BackupAgent processes do not open
        // settings.preferences_pb before onRestoreFinished() completes.
    }

    fun ensureTelemetryInitialized() {
        if (!telemetryInitialized.compareAndSet(false, true)) {
            return
        }
        val isTelemetryEnabled = settingsRepository.isTelemetryEnabledBlocking()
        if (isTelemetryEnabled) {
            openTelemetryRum = initializeOTel(settingsRepository)
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient(okHttpClient)
            .components {
                add(SvgDecoder.Factory())
            }
            .crossfade(true)
            .build()
    }

    private fun initializeOTel(settingsRepository: SettingsRepository): OpenTelemetryRum {
        val backendUrl = settingsRepository.getBackendUrlBlocking()
        val otlpEndpoint = "$backendUrl/otlp"

        return OpenTelemetryRumInitializer.initialize(
            context = this,
            configuration = {
                httpExport {
                    baseUrl = otlpEndpoint
                }
                session {
                    backgroundInactivityTimeout = 15.minutes
                    maxLifetime = 4.days
                }
                globalAttributes {
                    Attributes.builder()
                        .put(stringKey("service.name"), "porturl-android")
                        .put(stringKey("service.version"), BuildConfig.VERSION_NAME)
                        .put(stringKey("deployment.environment"), if (BuildConfig.DEBUG) "development" else "production")
                        .build()
                }
            }
        )
    }
}
