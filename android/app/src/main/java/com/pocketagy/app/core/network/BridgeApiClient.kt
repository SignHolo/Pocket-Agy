package com.pocketagy.app.core.network

import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.core.model.PairExchangeRequest
import com.pocketagy.app.core.model.PairExchangeResponse
import com.pocketagy.app.core.model.ProjectsResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

class BridgeApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json,
) {
    suspend fun checkHealth(baseUrl: String): Result<HealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/health")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("Health check failed (${response.code}): $body")
                }
                json.decodeFromString(HealthResponse.serializer(), body)
            }
        }
    }

    suspend fun exchangePin(
        baseUrl: String,
        pin: String,
        deviceName: String,
    ): Result<PairExchangeResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = json.encodeToString(
                PairExchangeRequest.serializer(),
                PairExchangeRequest(pin = pin, deviceName = deviceName),
            )
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/v1/pair/exchange")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("Pairing failed (${response.code}): $body")
                }
                json.decodeFromString(PairExchangeResponse.serializer(), body)
            }
        }
    }

    suspend fun fetchProjects(
        baseUrl: String,
        accessToken: String,
    ): Result<ProjectsResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/api/v1/projects")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("Failed to fetch projects (${response.code}): $body")
                }
                json.decodeFromString(ProjectsResponse.serializer(), body)
            }
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
