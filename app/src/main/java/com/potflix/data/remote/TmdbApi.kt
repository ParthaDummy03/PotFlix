package com.potflix.data.remote

import com.potflix.data.remote.dto.TmdbVideoResponse
import retrofit2.http.GET
import retrofit2.http.Query

interface TmdbApi {
    @GET("3/search/person")
    suspend fun searchPerson(
        @Query("query") query: String,
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbPersonSearchResponse

    @GET("3/person/{person_id}/combined_credits")
    suspend fun getPersonCombinedCredits(
        @retrofit2.http.Path("person_id") personId: Int,
        @Query("language") language: String = "en-US"
    ): TmdbPersonCombinedCreditsResponse

    @GET("3/search/multi")
    suspend fun searchMulti(
        @Query("query") query: String,
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbSearchResponse

    @GET("3/search/movie")
    suspend fun searchMovie(
        @Query("query") query: String,
        @Query("primary_release_year") year: Int?,
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbSearchResponse

    @GET("3/search/tv")
    suspend fun searchTv(
        @Query("query") query: String,
        @Query("first_air_date_year") year: Int?,
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbSearchResponse
    
    @GET("3/trending/all/week")
    suspend fun getTrending(
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbSearchResponse

    @GET("3/movie/popular")
    suspend fun getPopularMovies(
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbSearchResponse

    @GET("3/movie/now_playing")
    suspend fun getNowPlayingMovies(
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbSearchResponse

    @GET("3/tv/popular")
    suspend fun getPopularTv(
        @Query("language") language: String = "en-US",
        @Query("page") page: Int = 1
    ): TmdbSearchResponse

    @GET("3/tv/{tv_id}/season/{season_number}")
    suspend fun getTvSeason(
        @retrofit2.http.Path("tv_id") tvId: Int,
        @retrofit2.http.Path("season_number") seasonNumber: Int,
        @Query("language") language: String = "en-US"
    ): TmdbSeasonResponse
    
    @GET("3/movie/{movie_id}")
    suspend fun getMovieDetail(
        @retrofit2.http.Path("movie_id") movieId: Int,
        @Query("append_to_response") appendToResponse: String = "credits",
        @Query("language") language: String = "en-US"
    ): TmdbDetailDto
    
    @GET("3/tv/{tv_id}")
    suspend fun getTvDetail(
        @retrofit2.http.Path("tv_id") tvId: Int,
        @Query("append_to_response") appendToResponse: String = "credits",
        @Query("language") language: String = "en-US"
    ): TmdbDetailDto
}

data class TmdbSearchResponse(
    val results: List<TmdbMovieDto>
)

data class TmdbPersonSearchResponse(val results: List<TmdbPersonDto>)
data class TmdbPersonDto(val id: Int, val name: String, val known_for_department: String?, val popularity: Double?)
data class TmdbPersonCombinedCreditsResponse(val crew: List<TmdbPersonCreditDto>?)
data class TmdbPersonCreditDto(
    val id: Int,
    val title: String?,
    val name: String?,
    val release_date: String?,
    val first_air_date: String?,
    val media_type: String?,
    val job: String?
)

data class TmdbMovieDto(
    val id: Int,
    val title: String?,
    val name: String?,
    val overview: String?,
    val poster_path: String?,
    val backdrop_path: String?,
    val vote_average: Double?,
    val release_date: String?,
    val first_air_date: String?,
    val media_type: String?,
    val genre_ids: List<Int>?,
    val original_language: String?
)

data class TmdbSeasonResponse(
    val _id: String?,
    val name: String?,
    val overview: String?,
    val season_number: Int,
    val episodes: List<TmdbEpisodeDto>
)

data class TmdbEpisodeDto(
    val id: Int,
    val name: String?,
    val overview: String?,
    val episode_number: Int,
    val still_path: String?
)

data class TmdbDetailDto(
    val poster_path: String?,
    val backdrop_path: String?,
    val release_date: String?,
    val first_air_date: String?,
    val overview: String?,
    val genres: List<TmdbGenre>?,
    val original_language: String?,
    val runtime: Int?, // For movies
    val episode_run_time: List<Int>?, // For TV
    val credits: TmdbCredits?,
    val created_by: List<TmdbCreator>?,
    val release_dates: TmdbReleaseDates?,
    val content_ratings: TmdbContentRatings?,
    val vote_average: Double?,
    val images: TmdbImages?,
    val videos: TmdbVideoResponse?
)

data class TmdbImages(
    val logos: List<TmdbImageDto>?
)

data class TmdbImageDto(
    val file_path: String?,
    val iso_639_1: String?
)

data class TmdbGenre(
    val id: Int,
    val name: String
)

data class TmdbCredits(
    val cast: List<TmdbCast>?,
    val crew: List<TmdbCrew>?
)

data class TmdbCrew(
    val name: String,
    val job: String?
)

data class TmdbCreator(
    val name: String
)

data class TmdbReleaseDates(
    val results: List<TmdbCountryRelease>?
)

data class TmdbCountryRelease(
    val iso_3166_1: String?,
    val release_dates: List<TmdbReleaseDate>?
)

data class TmdbReleaseDate(
    val certification: String?
)

data class TmdbContentRatings(
    val results: List<TmdbCountryRating>?
)

data class TmdbCountryRating(
    val iso_3166_1: String?,
    val rating: String?
)

data class TmdbCast(
    val name: String,
    val character: String?,
    val order: Int
)
