package com.aissist.app.data.api

import com.aissist.app.BuildConfig
import com.aissist.app.data.SettingsStore
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

interface AissistApi {
    @GET("api/v1/me") suspend fun me(): UserDto
    @PATCH("api/v1/me") suspend fun patchMe(@Body body: UserPatchDto): UserDto
    @GET("api/v1/geocode") suspend fun geocode(@Query("q") q: String): List<GeocodeDto>

    @GET("api/v1/interests") suspend fun interests(): List<InterestDto>
    @POST("api/v1/interests") suspend fun createInterest(@Body body: InterestInDto): InterestDto
    @PATCH("api/v1/interests/{id}") suspend fun patchInterest(@Path("id") id: Int, @Body body: InterestPatchDto): InterestDto
    @DELETE("api/v1/interests/{id}") suspend fun deleteInterest(@Path("id") id: Int): Response<Unit>
    @POST("api/v1/interests/{id}/preview") suspend fun preview(@Path("id") id: Int): PreviewDto

    @GET("api/v1/digests") suspend fun digests(@Query("limit") limit: Int): List<DigestSummaryDto>
    @GET("api/v1/items") suspend fun items(@Query("since") since: String?, @Query("limit") limit: Int): ItemsPageDto
    @POST("api/v1/feedback") suspend fun feedback(@Body body: FeedbackBatchDto): FeedbackResultDto

    /** JSON `null` when the user has no runs yet. */
    @GET("api/v1/runs/latest") suspend fun latestRun(): JsonElement
    @POST("api/v1/runs") suspend fun startRun(): Response<JsonObject>

    @GET("api/v1/instructions") suspend fun instructions(): List<InstructionDto>
    @POST("api/v1/instructions") suspend fun createInstruction(@Body body: InstructionInDto): InstructionDto
    @PATCH("api/v1/instructions/{id}") suspend fun patchInstruction(@Path("id") id: Int, @Body body: InstructionPatchDto): InstructionDto
    @DELETE("api/v1/instructions/{id}") suspend fun deleteInstruction(@Path("id") id: Int): Response<Unit>

    @GET("api/v1/taste-profile") suspend fun tasteProfile(): TasteProfileDto
    @POST("api/v1/taste-profile/refresh") suspend fun refreshTasteProfile(): Response<JsonObject>
}

class NotConfiguredException : IllegalStateException("The server is not configured yet")

/** Builds (and caches) a Retrofit client for the configured server and token. */
class ApiProvider(private val settings: SettingsStore) {
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS) // interest previews run a full LLM call
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        })
        .build()

    private var cachedKey: Pair<String, String>? = null
    private var cached: AissistApi? = null

    suspend fun api(): AissistApi {
        val s = settings.current()
        if (!s.isConfigured) throw NotConfiguredException()
        return get(s.serverUrl, s.token)
    }

    @Synchronized
    fun get(baseUrl: String, token: String): AissistApi {
        val key = baseUrl to token
        cached?.let { if (cachedKey == key) return it }
        return build(baseUrl, token).also { cached = it; cachedKey = key }
    }

    fun build(baseUrl: String, token: String): AissistApi {
        val client = baseClient.newBuilder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer $token").build())
            }
            .build()
        return Retrofit.Builder()
            .baseUrl(Links.normalizeBaseUrl(baseUrl))
            .client(client)
            .addConverterFactory(AppJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(AissistApi::class.java)
    }
}
