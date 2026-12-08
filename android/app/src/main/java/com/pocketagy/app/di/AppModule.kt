package com.pocketagy.app.di

import android.content.Context
import androidx.room.Room
import com.pocketagy.app.core.network.BridgeApiClient
import com.pocketagy.app.core.storage.ConnectionStore
import com.pocketagy.app.core.storage.PocketAgyDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideBridgeApiClient(
        httpClient: OkHttpClient,
        json: Json,
    ): BridgeApiClient = BridgeApiClient(httpClient = httpClient, json = json)

    @Provides
    @Singleton
    fun provideConnectionStore(
        @ApplicationContext context: Context,
    ): ConnectionStore = ConnectionStore(context)

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
    ): PocketAgyDatabase = Room.databaseBuilder(
        context,
        PocketAgyDatabase::class.java,
        "pocket_agy.db",
    ).fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}
