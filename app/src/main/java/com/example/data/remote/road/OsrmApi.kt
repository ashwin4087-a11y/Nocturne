package com.example.data.remote.road

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class OsrmRouteResponse(
    @param:Json(name = "code") val code: String? = null,
    @param:Json(name = "message") val message: String? = null,
    @param:Json(name = "routes") val routes: List<OsrmRouteDto>? = null
)

@JsonClass(generateAdapter = true)
data class OsrmRouteDto(
    @param:Json(name = "distance") val distanceMeters: Double? = null,
    @param:Json(name = "duration") val durationSeconds: Double? = null,
    @param:Json(name = "geometry") val geometry: OsrmGeometryDto? = null,
    @param:Json(name = "legs") val legs: List<OsrmLegDto>? = null
)

@JsonClass(generateAdapter = true)
data class OsrmGeometryDto(
    @param:Json(name = "type") val type: String? = null,
    @param:Json(name = "coordinates") val coordinates: List<List<Double>>? = null
)

@JsonClass(generateAdapter = true)
data class OsrmLegDto(
    @param:Json(name = "summary") val summary: String? = null
)

interface OsrmApiService {
    @GET("route/v1/driving/{coordinates}")
    suspend fun getDrivingRoute(
        @Header("User-Agent") userAgent: String,
        @Path("coordinates", encoded = true) coordinates: String,
        @Query("overview") overview: String = "full",
        @Query("geometries") geometries: String = "geojson",
        @Query("alternatives") alternatives: Boolean = false
    ): Response<OsrmRouteResponse>
}

object OsrmApiClient {
    const val DEFAULT_BASE_URL = "https://router.project-osrm.org/"

    fun create(baseUrl: String = DEFAULT_BASE_URL): OsrmApiService {
        require(baseUrl.startsWith("https://")) {
            "OSRM base URL must use HTTPS"
        }
        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl(if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create())
            .build()
            .create(OsrmApiService::class.java)
    }
}
