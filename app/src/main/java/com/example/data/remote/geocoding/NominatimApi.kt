package com.example.data.remote.geocoding

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class NominatimPlaceDto(
    @param:Json(name = "place_id") val placeId: Long,
    @param:Json(name = "display_name") val displayName: String,
    @param:Json(name = "name") val name: String? = null,
    @param:Json(name = "lat") val lat: String,
    @param:Json(name = "lon") val lon: String,
    @param:Json(name = "category") val category: String? = null,
    @param:Json(name = "type") val type: String? = null,
    @param:Json(name = "address") val address: NominatimAddressDto? = null
)

@JsonClass(generateAdapter = true)
data class NominatimAddressDto(
    @param:Json(name = "road") val road: String? = null,
    @param:Json(name = "pedestrian") val pedestrian: String? = null,
    @param:Json(name = "neighbourhood") val neighbourhood: String? = null,
    @param:Json(name = "suburb") val suburb: String? = null,
    @param:Json(name = "quarter") val quarter: String? = null,
    @param:Json(name = "city_district") val cityDistrict: String? = null,
    @param:Json(name = "hamlet") val hamlet: String? = null,
    @param:Json(name = "county") val county: String? = null,
    @param:Json(name = "city") val city: String? = null,
    @param:Json(name = "town") val town: String? = null,
    @param:Json(name = "village") val village: String? = null,
    @param:Json(name = "state") val state: String? = null,
    @param:Json(name = "postcode") val postcode: String? = null,
    @param:Json(name = "country") val country: String? = null
)

@JsonClass(generateAdapter = true)
data class NominatimReverseDto(
    @param:Json(name = "place_id") val placeId: Long? = null,
    @param:Json(name = "display_name") val displayName: String? = null,
    @param:Json(name = "name") val name: String? = null,
    @param:Json(name = "lat") val lat: String? = null,
    @param:Json(name = "lon") val lon: String? = null,
    @param:Json(name = "address") val address: NominatimAddressDto? = null
)

interface NominatimApiService {
    @GET("search")
    suspend fun searchPlaces(
        @Header("User-Agent") userAgent: String,
        @Query("q") query: String,
        @Query("format") format: String = "jsonv2",
        @Query("addressdetails") addressDetails: Int = 1,
        @Query("limit") limit: Int = 8
    ): Response<List<NominatimPlaceDto>>

    @GET("reverse")
    suspend fun reverseGeocode(
        @Header("User-Agent") userAgent: String,
        @Query("lat") lat: Double,
        @Query("lon") lon: Double,
        @Query("format") format: String = "jsonv2",
        @Query("addressdetails") addressDetails: Int = 1,
        @Query("zoom") zoom: Int = 18
    ): Response<NominatimReverseDto>
}

object NominatimApiClient {
    const val DEFAULT_BASE_URL = "https://nominatim.openstreetmap.org/"

    fun create(baseUrl: String = DEFAULT_BASE_URL): NominatimApiService {
        require(baseUrl.startsWith("https://")) {
            "Nominatim base URL must use HTTPS"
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
            .create(NominatimApiService::class.java)
    }
}
