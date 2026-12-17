package org.friesoft.porturl.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import net.openid.appauth.AuthState
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import com.fasterxml.jackson.databind.JavaType
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import org.friesoft.porturl.AppLocaleManager
import org.friesoft.porturl.BuildConfig
import org.friesoft.porturl.data.auth.SslUtils
import retrofit2.Converter
import java.lang.reflect.Type
import org.friesoft.porturl.client.api.ApplicationApi
import org.friesoft.porturl.client.api.BrandingApi
import org.friesoft.porturl.client.api.CategoryApi
import org.friesoft.porturl.client.api.ImageApi
import org.friesoft.porturl.client.api.UserApi
import org.friesoft.porturl.client.api.AdminApi
import org.friesoft.porturl.data.auth.AuthInterceptor
import org.friesoft.porturl.data.auth.AuthStateManager
import org.friesoft.porturl.data.repository.SettingsRepository
import retrofit2.Retrofit
import javax.inject.Named
import javax.inject.Singleton

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual
import java.util.UUID

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    private object UUIDSerializer : KSerializer<UUID> {
        override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("UUID", PrimitiveKind.STRING)
        override fun serialize(encoder: Encoder, value: UUID) = encoder.encodeString(value.toString())
        override fun deserialize(decoder: Decoder): UUID = UUID.fromString(decoder.decodeString())
    }

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        serializersModule = SerializersModule {
            contextual(UUIDSerializer)
        }
    }

    private fun createOkHttpClient(
        context: Context,
        dynamicBaseUrlInterceptor: org.friesoft.porturl.data.auth.DynamicBaseUrlInterceptor,
        authInterceptor: AuthInterceptor? = null,
        demoImageInterceptor: org.friesoft.porturl.data.demo.DemoImageInterceptor? = null
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .apply {
                if (demoImageInterceptor != null) {
                    addInterceptor(demoImageInterceptor)
                }
            }
            .addInterceptor(dynamicBaseUrlInterceptor)
            .apply {
                if (authInterceptor != null) {
                    addInterceptor(authInterceptor)
                }
            }
            .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        if (BuildConfig.DEBUG) {
            val logging = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.HEADERS
                redactHeader("Authorization")
                redactHeader("Cookie")
            }
            builder.addInterceptor(logging)
            SslUtils.applySelfSignedTrust(context, builder)
        }
        return builder.build()
    }

    @Provides
    @Singleton
    @Named("io_dispatcher")
    fun provideIoDispatcher(): kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO

    private fun createRetrofit(
        okHttpClient: OkHttpClient,
        json: Json,
        yamlMapper: ObjectMapper? = null
    ): Retrofit {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(org.friesoft.porturl.data.auth.DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(ScalarsConverterFactory.create())
            .apply {
                if (yamlMapper != null) {
                    addConverterFactory(YamlConverterFactory(yamlMapper))
                }
            }
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
    }

    // --- CLIENT FOR SHORT-TIMEOUT REACHABILITY PROBES ---
    @Singleton
    @Provides
    @Named("probe_client")
    fun provideProbeOkHttpClient(
        @ApplicationContext context: Context
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        if (BuildConfig.DEBUG) {
            SslUtils.applySelfSignedTrust(context, builder)
        }
        return builder.build()
    }

    // --- CLIENT FOR UNAUTHENTICATED CALLS (e.g., fetching config & Coil images) ---
    @Singleton
    @Provides
    @Named("unauthenticated_client")
    fun provideUnauthenticatedOkHttpClient(
        @ApplicationContext context: Context,
        dynamicBaseUrlInterceptor: org.friesoft.porturl.data.auth.DynamicBaseUrlInterceptor,
        demoImageInterceptor: org.friesoft.porturl.data.demo.DemoImageInterceptor
    ): OkHttpClient = createOkHttpClient(
        context = context,
        dynamicBaseUrlInterceptor = dynamicBaseUrlInterceptor,
        demoImageInterceptor = demoImageInterceptor
    )

    @Singleton
    @Provides
    @Named("unauthenticated_retrofit")
    fun provideUnauthenticatedRetrofit(
        @Named("unauthenticated_client") okHttpClient: OkHttpClient,
        json: Json
    ): Retrofit = createRetrofit(okHttpClient, json)

    // --- CLIENT FOR AUTHENTICATED API CALLS ---
    @Singleton
    @Provides
    @Named("authenticated_client")
    fun provideAuthenticatedOkHttpClient(
        @ApplicationContext context: Context,
        dynamicBaseUrlInterceptor: org.friesoft.porturl.data.auth.DynamicBaseUrlInterceptor,
        authInterceptor: AuthInterceptor
    ): OkHttpClient = createOkHttpClient(context, dynamicBaseUrlInterceptor, authInterceptor)

    @Singleton
    @Provides
    @Named("authenticated_retrofit")
    fun provideAuthenticatedRetrofit(
        @Named("authenticated_client") okHttpClient: OkHttpClient,
        json: Json
    ): Retrofit = createRetrofit(okHttpClient, json)

    @Singleton
    @Provides
    @Named("yaml_mapper")
    fun provideYamlObjectMapper(): ObjectMapper = ObjectMapper(YAMLFactory())
        .registerKotlinModule()
        .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    @Singleton
    @Provides
    @Named("admin_retrofit")
    fun provideAdminRetrofit(
        @Named("authenticated_client") okHttpClient: OkHttpClient,
        @Named("yaml_mapper") yamlMapper: ObjectMapper,
        json: Json
    ): Retrofit = createRetrofit(okHttpClient, json, yamlMapper)

    private class YamlConverterFactory(private val mapper: ObjectMapper) : Converter.Factory() {
        private val mediaType = "application/x-yaml".toMediaType()

        override fun requestBodyConverter(
            type: Type,
            parameterAnnotations: Array<out Annotation>,
            methodAnnotations: Array<out Annotation>,
            retrofit: Retrofit
        ): Converter<*, RequestBody>? {
            if (type != org.friesoft.porturl.client.model.ExportData::class.java) {
                return null
            }
            val javaType = mapper.typeFactory.constructType(type)
            val writer = mapper.writerFor(javaType)
            return Converter<Any, RequestBody> { value ->
                val bytes = writer.writeValueAsBytes(value)
                bytes.toRequestBody(mediaType)
            }
        }

        override fun responseBodyConverter(
            type: Type,
            annotations: Array<out Annotation>,
            retrofit: Retrofit
        ): Converter<ResponseBody, *>? {
            if (type != org.friesoft.porturl.client.model.ExportData::class.java) {
                return null
            }
            val javaType: JavaType = mapper.typeFactory.constructType(type)
            val reader = mapper.readerFor(javaType)
            return Converter<ResponseBody, Any> { value ->
                value.use { reader.readValue<Any>(it.byteStream()) }
            }
        }
    }

    @Singleton
    @Provides
    fun provideApplicationApi(
        @Named("authenticated_retrofit") retrofit: Retrofit,
        demoModeManager: org.friesoft.porturl.data.demo.DemoModeManager,
        demoStore: org.friesoft.porturl.data.demo.DemoBackendStore
    ): ApplicationApi = org.friesoft.porturl.data.demo.DelegatingApplicationApi(
        realApi = retrofit.create(ApplicationApi::class.java),
        demoModeManager = demoModeManager,
        demoStore = demoStore
    )

    @Singleton
    @Provides
    fun provideCategoryApi(
        @Named("authenticated_retrofit") retrofit: Retrofit,
        demoModeManager: org.friesoft.porturl.data.demo.DemoModeManager,
        demoStore: org.friesoft.porturl.data.demo.DemoBackendStore
    ): CategoryApi = org.friesoft.porturl.data.demo.DelegatingCategoryApi(
        realApi = retrofit.create(CategoryApi::class.java),
        demoModeManager = demoModeManager,
        demoStore = demoStore
    )

    @Singleton
    @Provides
    fun provideUserApi(
        @Named("authenticated_retrofit") retrofit: Retrofit,
        demoModeManager: org.friesoft.porturl.data.demo.DemoModeManager,
        demoStore: org.friesoft.porturl.data.demo.DemoBackendStore
    ): UserApi = org.friesoft.porturl.data.demo.DelegatingUserApi(
        realApi = retrofit.create(UserApi::class.java),
        demoModeManager = demoModeManager,
        demoStore = demoStore
    )

    @Singleton
    @Provides
    fun provideImageApi(
        @Named("authenticated_retrofit") retrofit: Retrofit,
        demoModeManager: org.friesoft.porturl.data.demo.DemoModeManager,
        demoStore: org.friesoft.porturl.data.demo.DemoBackendStore
    ): ImageApi = org.friesoft.porturl.data.demo.DelegatingImageApi(
        realApi = retrofit.create(ImageApi::class.java),
        demoModeManager = demoModeManager,
        demoStore = demoStore
    )

    @Singleton
    @Provides
    fun provideAdminApi(
        @Named("admin_retrofit") retrofit: Retrofit,
        demoModeManager: org.friesoft.porturl.data.demo.DemoModeManager,
        demoStore: org.friesoft.porturl.data.demo.DemoBackendStore
    ): AdminApi = org.friesoft.porturl.data.demo.DelegatingAdminApi(
        realApi = retrofit.create(AdminApi::class.java),
        demoModeManager = demoModeManager,
        demoStore = demoStore
    )

    @Singleton
    @Provides
    fun provideBrandingApi(
        @Named("unauthenticated_retrofit") retrofit: Retrofit,
        demoModeManager: org.friesoft.porturl.data.demo.DemoModeManager,
        demoStore: org.friesoft.porturl.data.demo.DemoBackendStore
    ): BrandingApi = org.friesoft.porturl.data.demo.DelegatingBrandingApi(
        realApi = retrofit.create(BrandingApi::class.java),
        demoModeManager = demoModeManager,
        demoStore = demoStore
    )

    @Singleton
    @Provides
    @Named("authenticated_restore_api")
    fun provideAuthenticatedRestoreCredentialApi(
        @Named("authenticated_retrofit") retrofit: Retrofit
    ): org.friesoft.porturl.client.api.RestoreCredentialApi =
        retrofit.create(org.friesoft.porturl.client.api.RestoreCredentialApi::class.java)

    @Singleton
    @Provides
    @Named("unauthenticated_restore_api")
    fun provideUnauthenticatedRestoreCredentialApi(
        @Named("unauthenticated_retrofit") retrofit: Retrofit
    ): org.friesoft.porturl.client.api.RestoreCredentialApi =
        retrofit.create(org.friesoft.porturl.client.api.RestoreCredentialApi::class.java)

    @Singleton
    @Provides
    @Named("pinned_no_redirect_client")
    fun providePinnedNoRedirectOkHttpClient(
        @Named("unauthenticated_client") baseClient: OkHttpClient
    ): OkHttpClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    @Singleton
    @Provides
    @Named("pinned_no_redirect_retrofit")
    fun providePinnedNoRedirectRetrofit(
        @Named("pinned_no_redirect_client") okHttpClient: OkHttpClient,
        json: Json
    ): Retrofit = createRetrofit(okHttpClient, json)

    @Singleton
    @Provides
    fun providePinnedRestoreRefreshApi(
        @Named("pinned_no_redirect_retrofit") retrofit: Retrofit
    ): org.friesoft.porturl.data.auth.PinnedRestoreRefreshApi =
        retrofit.create(org.friesoft.porturl.data.auth.PinnedRestoreRefreshApi::class.java)

    @Singleton
    @Provides
    fun providePinnedRestoreRevokeApi(
        @Named("pinned_no_redirect_retrofit") retrofit: Retrofit
    ): org.friesoft.porturl.data.auth.PinnedRestoreRevokeApi =
        retrofit.create(org.friesoft.porturl.data.auth.PinnedRestoreRevokeApi::class.java)

    @Provides
    @Singleton
    fun provideContext(@ApplicationContext context: Context): Context {
        return context
    }

    @Provides
    @Singleton
    fun provideAppLocaleManager(
        @ApplicationContext context: Context
    ): AppLocaleManager = AppLocaleManager(context)

    @Provides
    @Singleton
    fun provideAuthStateManager(context: Context): AuthStateManager {
        return AuthStateManager.getInstance(context)
    }

    @Provides
    fun provideAuthState(authStateManager: AuthStateManager): AuthState {
        return authStateManager.current
    }
}