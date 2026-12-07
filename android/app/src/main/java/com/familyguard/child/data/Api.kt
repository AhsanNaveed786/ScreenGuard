package com.familyguard.child.data

import android.content.Context
import com.google.gson.JsonObject
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.*

data class Claim(val code: String, val device_name: String, val fcm_token: String? = null)

data class Paired(
    val id: Int,
    val device_token: String,
    val parent_label: String?,
    val recovery_code: String?,
    val recovery_version: Int,
)

data class Rule(val phone_number: String, val rule_type: String)

data class Policy(
    val recovery_version: Int,
    val recovery_verifier_hash: String?,
    val rules: List<Rule>,
)

data class Command(val id: Int, val type: String, val payload: JsonObject)

data class State(
    val lock_state: Boolean,
    val internet_blocked: Boolean,
    val call_mode: String,
    val uninstall_protected: Boolean,
    val device_owner_active: Boolean,
    val block_safe_boot: Boolean,
    val block_factory_reset: Boolean,
    val block_add_user: Boolean,
)

data class Ack(val status: String, val detail: String, val state: State)

data class Heartbeat(
    val battery: Int,
    val online: Boolean,
    val state: State,
    val recovery_installed: Int,
    val fcm_token: String?,
)

data class Recovery(val event_id: String, val reason: String, val state: State)

interface ApiService {
    @POST("device/activity") suspend fun activity(@Body body: ActivityReport): JsonObject

    @GET("health") suspend fun health(): JsonObject

    @POST("pairing/claim") suspend fun claim(@Body body: Claim): Paired

    @GET("device/policy") suspend fun policy(): Policy

    @GET("device/commands/pending") suspend fun pending(): List<Command>

    @POST("device/commands/{id}/result")
    suspend fun result(@Path("id") id: Int, @Body body: Ack): JsonObject

    @POST("device/heartbeat") suspend fun heartbeat(@Body body: Heartbeat): JsonObject

    @POST("device/recovery-events") suspend fun recovered(@Body body: Recovery): JsonObject

    @POST("device/boot-report")
    suspend fun bootReport(@Body report: Map<String, String>): JsonObject

    @POST("device/unlock-request") suspend fun requestUnlock(): JsonObject
}

// Parent-only operations explicitly require a parent JWT. Never store one on a child phone.
interface ParentApi {
    @POST("auth/register") suspend fun register(@Body body: JsonObject): JsonObject

    @POST("auth/login") suspend fun login(@Body body: JsonObject): JsonObject

    @GET("auth/me") suspend fun me(@Header("Authorization") jwt: String): JsonObject

    @POST("pairing/code") suspend fun pair(@Header("Authorization") jwt: String): JsonObject

    @GET("devices") suspend fun devices(@Header("Authorization") jwt: String): List<JsonObject>

    @GET("devices/{id}")
    suspend fun device(@Path("id") id: Int, @Header("Authorization") jwt: String): JsonObject

    @DELETE("devices/{id}")
    suspend fun unlink(
        @Path("id") id: Int,
        @Header("Authorization") jwt: String,
    ): retrofit2.Response<Void>

    @POST("devices/{id}/commands")
    suspend fun enqueue(
        @Path("id") id: Int,
        @Header("Authorization") jwt: String,
        @Body body: JsonObject,
    ): JsonObject

    @GET("devices/{id}/commands")
    suspend fun history(
        @Path("id") id: Int,
        @Header("Authorization") jwt: String,
        @Query("before") before: Int? = null,
    ): List<JsonObject>

    @GET("devices/{id}/call-rules")
    suspend fun rules(@Path("id") id: Int, @Header("Authorization") jwt: String): List<JsonObject>

    @POST("devices/{id}/call-rules")
    suspend fun add(
        @Path("id") id: Int,
        @Header("Authorization") jwt: String,
        @Body body: JsonObject,
    ): JsonObject

    @PUT("devices/{id}/call-rules/{rule}")
    suspend fun edit(
        @Path("id") id: Int,
        @Path("rule") rule: Int,
        @Header("Authorization") jwt: String,
        @Body body: JsonObject,
    ): JsonObject

    @DELETE("devices/{id}/call-rules/{rule}")
    suspend fun remove(
        @Path("id") id: Int,
        @Path("rule") rule: Int,
        @Header("Authorization") jwt: String,
    ): retrofit2.Response<Void>

    @POST("devices/{id}/recovery-code")
    suspend fun rotate(@Path("id") id: Int, @Header("Authorization") jwt: String): JsonObject

    @GET("devices/{id}/events")
    suspend fun events(@Path("id") id: Int, @Header("Authorization") jwt: String): List<JsonObject>
}

object RetrofitClient {
    fun normalize(raw: String): String {
        val url = raw.trim().toHttpUrl()
        require(
            url.username.isEmpty() &&
                url.password.isEmpty() &&
                url.query == null &&
                url.fragment == null &&
                url.encodedPath == "/"
        ) {
            "Enter the server origin only"
        }
        require(url.isHttps) { "Enter the HTTPS backend origin" }
        return url.toString()
    }

    private val http =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(85, TimeUnit.SECONDS)
            .build()

    fun api(
        context: Context,
        origin: String = Store.sec(context).getString("origin", "")!!,
        token: String = Store.sec(context).getString("token", "")!!,
    ): ApiService {
        val client =
            http
                .newBuilder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    chain.proceed(
                        if (token.isEmpty()) req
                        else req.newBuilder().header("X-Device-Token", token).build()
                    )
                }
                .build()
        return Retrofit.Builder()
            .baseUrl(normalize(origin))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }
}
