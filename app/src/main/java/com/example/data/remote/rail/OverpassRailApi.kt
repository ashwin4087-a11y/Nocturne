package com.example.data.remote.rail

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.Header
import retrofit2.http.POST
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class OverpassResponseDto(
    @param:Json(name = "elements") val elements: List<OverpassElementDto>? = null,
    @param:Json(name = "remark") val remark: String? = null
)

@JsonClass(generateAdapter = true)
data class OverpassElementDto(
    @param:Json(name = "type") val type: String? = null,
    @param:Json(name = "id") val id: Long? = null,
    @param:Json(name = "tags") val tags: Map<String, String>? = null,
    @param:Json(name = "members") val members: List<OverpassMemberDto>? = null
)

@JsonClass(generateAdapter = true)
data class OverpassMemberDto(
    @param:Json(name = "type") val type: String? = null,
    @param:Json(name = "role") val role: String? = null,
    @param:Json(name = "geometry") val geometry: List<OverpassLatLonDto>? = null
)

@JsonClass(generateAdapter = true)
data class OverpassLatLonDto(
    @param:Json(name = "lat") val lat: Double? = null,
    @param:Json(name = "lon") val lon: Double? = null
)

interface OverpassRailApiService {
    @FormUrlEncoded
    @POST("api/interpreter")
    suspend fun queryRailRelations(
        @Header("User-Agent") userAgent: String,
        @Field("data") overpassQuery: String
    ): Response<OverpassResponseDto>
}

object OverpassRailApiClient {
    const val DEFAULT_BASE_URL = "https://overpass-api.de/"

    fun create(baseUrl: String = DEFAULT_BASE_URL): OverpassRailApiService {
        require(baseUrl.startsWith("https://")) {
            "Overpass base URL must use HTTPS"
        }
        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl(if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create())
            .build()
            .create(OverpassRailApiService::class.java)
    }
}
