package com.aliumujib.nibo.api

import com.aliumujib.nibo.data.SelectedPlace
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

/**
 * Data source for interacting with Google Places API.
 * Handles autocomplete, place details, and reverse geocoding.
 */
class PlacesDataSource(
    private val apiKey: String
) {
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val api: GooglePlacesApi = Retrofit.Builder()
        .baseUrl("https://maps.googleapis.com/maps/api/")
        .client(okHttpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(GooglePlacesApi::class.java)

    /**
     * Search for places based on a query string.
     */
    suspend fun searchPlaces(
        query: String,
        types: String? = PlaceTypes.REGIONS,
        location: String? = null,
        radius: Int? = null,
        language: String? = null
    ): Result<List<PlacePrediction>> {
        if (query.length < 2) {
            return Result.success(emptyList())
        }

        if (apiKey.isBlank()) {
            return Result.failure(PlacesApiException("API key is not configured"))
        }

        return try {
            val response = api.autocomplete(
                input = query,
                apiKey = apiKey,
                types = types,
                location = location,
                radius = radius,
                language = language
            )

            when (response.status) {
                "OK" -> {
                    Result.success(response.predictions)
                }
                "ZERO_RESULTS" -> {
                    Result.success(emptyList())
                }
                "REQUEST_DENIED" -> {
                    Result.failure(PlacesApiException("API request denied: ${response.errorMessage}"))
                }
                "INVALID_REQUEST" -> {
                    Result.failure(PlacesApiException("Invalid request: ${response.errorMessage}"))
                }
                else -> {
                    Result.failure(
                        PlacesApiException(response.errorMessage ?: "Unknown error: ${response.status}")
                    )
                }
            }
        } catch (e: Exception) {
            Result.failure(PlacesApiException("Network error: ${e.message}", e))
        }
    }

    /**
     * Reverse geocode coordinates to get place details.
     * Returns full SelectedPlace with name, address, and coordinates.
     * 
     * @param latitude Latitude coordinate
     * @param longitude Longitude coordinate
     * @param preferEstablishments If true, prioritizes businesses/POIs over addresses
     * @param language Optional language code (e.g., "en", "es")
     * @return Result with SelectedPlace if found, failure otherwise
     */
    suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        preferEstablishments: Boolean = true,
        language: String? = null
    ): Result<SelectedPlace> {
        if (apiKey.isBlank()) {
            return Result.failure(PlacesApiException("API key is not configured"))
        }

        return try {
            val latLng = "$latitude,$longitude"
            
            val response = api.reverseGeocode(
                latLng = latLng,
                apiKey = apiKey,
                language = language
            )

            when (response.status) {
                "OK" -> {
                    val result = if (preferEstablishments) {
                        // Prefer named places (POI, businesses) over generic addresses
                        response.results.firstOrNull { result ->
                            result.types.any { type ->
                                type in listOf(
                                    "point_of_interest",
                                    "establishment",
                                    "premise",
                                    "subpremise"
                                )
                            }
                        } ?: response.results.firstOrNull()
                    } else {
                        response.results.firstOrNull()
                    }
                    
                    if (result != null) {
                        val placeName = extractPlaceName(result)
                        
                        Result.success(
                            SelectedPlace(
                                placeId = result.placeId,
                                name = placeName,
                                address = result.formattedAddress,
                                latitude = latitude,
                                longitude = longitude
                            )
                        )
                    } else {
                        Result.failure(PlacesApiException("No place found at coordinates"))
                    }
                }
                "ZERO_RESULTS" -> {
                    Result.failure(PlacesApiException("No place found at coordinates"))
                }
                "REQUEST_DENIED" -> {
                    Result.failure(PlacesApiException("API request denied: ${response.errorMessage}"))
                }
                "INVALID_REQUEST" -> {
                    Result.failure(PlacesApiException("Invalid coordinates or parameters"))
                }
                "OVER_QUERY_LIMIT" -> {
                    Result.failure(PlacesApiException("API quota exceeded. Try again later."))
                }
                else -> {
                    Result.failure(
                        PlacesApiException(response.errorMessage ?: "Unknown error: ${response.status}")
                    )
                }
            }
        } catch (e: Exception) {
            Result.failure(PlacesApiException("Network error: ${e.message}", e))
        }
    }

    /**
     * Extract a meaningful place name from geocode result.
     * Priority: POI name > Premise > Street address > Locality
     */
    private fun extractPlaceName(result: GeocodeResult): String {
        // 1. Check if there's a specific establishment/POI name
        result.addressComponents.find { component ->
            component.types.contains("establishment") || 
            component.types.contains("point_of_interest")
        }?.let { return it.longName }
        
        // 2. Check for premise (building name)
        result.addressComponents.find { component ->
            component.types.contains("premise")
        }?.let { return it.longName }
        
        // 3. Check for street number + route (street address)
        val streetNumber = result.addressComponents.find { 
            it.types.contains("street_number") 
        }?.longName
        val route = result.addressComponents.find { 
            it.types.contains("route") 
        }?.longName
        
        if (streetNumber != null && route != null) {
            return "$streetNumber $route"
        }
        if (route != null) return route
        
        // 4. Fall back to locality (neighborhood/city)
        result.addressComponents.find { component ->
            component.types.contains("locality") ||
            component.types.contains("sublocality") ||
            component.types.contains("neighborhood")
        }?.let { return it.longName }
        
        // 5. Last resort: use formatted address or coordinates label
        return result.formattedAddress.substringBefore(',').trim()
    }

    /**
     * Get details for a specific place by its ID.
     */
    suspend fun getPlaceDetails(placeId: String): Result<SelectedPlace> {
        return try {
            val response = api.getPlaceDetails(
                placeId = placeId,
                apiKey = apiKey
            )

            when (response.status) {
                "OK" -> {
                    val result = response.result
                    if (result != null) {
                        Result.success(
                            SelectedPlace(
                                placeId = result.placeId,
                                name = result.name,
                                address = result.formattedAddress,
                                latitude = result.geometry.location.lat,
                                longitude = result.geometry.location.lng
                            )
                        )
                    } else {
                        Result.failure(PlacesApiException("Place details not found"))
                    }
                }
                else -> {
                    Result.failure(
                        PlacesApiException(response.errorMessage ?: "Unknown error: ${response.status}")
                    )
                }
            }
        } catch (e: Exception) {
            Result.failure(PlacesApiException("Network error: ${e.message}", e))
        }
    }
}

class PlacesApiException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)
