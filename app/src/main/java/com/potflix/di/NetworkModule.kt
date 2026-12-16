package com.potflix.di

import com.potflix.data.remote.PotFlixApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    @Named("plain")
    fun providePlainOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.NONE
            })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    @Provides
    @Singleton
    @Named("tmdb")
    fun provideTmdbOkHttpClient(
        @Named("plain") plainClient: OkHttpClient
    ): OkHttpClient {
        return plainClient.newBuilder()
            .addInterceptor { chain ->
                val original = chain.request()
                if (!original.url.host.equals("api.themoviedb.org", ignoreCase = true)) {
                    throw IOException("TMDB client only accepts api.themoviedb.org requests.")
                }
                val apiKey = com.potflix.BuildConfig.TMDB_API_KEY.trim()
                if (apiKey.isBlank()) {
                    throw IOException("TMDB_API_KEY is missing. Add TMDB_API_KEY to local.properties or configure the GitHub Actions secret.")
                }
                val url = original.url.newBuilder()
                    .setQueryParameter("api_key", apiKey)
                    .build()
                chain.proceed(original.newBuilder().url(url).build())
            }
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(@Named("tmdb") okHttpClient: OkHttpClient): Retrofit {
        return Retrofit.Builder()
            .baseUrl("https://api.themoviedb.org/")
            .client(okHttpClient)
            .addConverterFactory(retrofit2.converter.gson.GsonConverterFactory.create())
            .build()
    }

    @Provides
    @Singleton
    fun providePotFlixApi(retrofit: Retrofit): PotFlixApi {
        return retrofit.create(PotFlixApi::class.java)
    }

    @Provides
    @Singleton
    fun provideGson(): com.google.gson.Gson {
        return com.google.gson.Gson()
    }

    @Provides
    @Singleton
    fun provideTmdbApi(retrofit: Retrofit): com.potflix.data.remote.TmdbApi {
        return retrofit.create(com.potflix.data.remote.TmdbApi::class.java)
    }

    @Provides
    @Singleton
    fun provideAListScraper(
        @Named("plain") okHttpClient: OkHttpClient
    ): com.potflix.data.remote.AListScraper {
        return com.potflix.data.remote.AListScraper(okHttpClient, "https://cdn.nagordola.com.bd/")
    }
}
