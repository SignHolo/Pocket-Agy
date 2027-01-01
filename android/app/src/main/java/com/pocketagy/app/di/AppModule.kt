package com.pocketagy.app.di

import android.content.Context
import androidx.room.Room
import com.pocketagy.app.core.akagi.AkagiAlarmScheduler
import com.pocketagy.app.core.akagi.AkagiTimerDao
import com.pocketagy.app.core.akagi.AkagiTimerDatabase
import com.pocketagy.app.core.network.BridgeApiClient
import com.pocketagy.app.core.network.BridgeWebSocket
import com.pocketagy.app.core.network.NetworkMonitor
import com.pocketagy.app.core.security.TokenCipher
import com.pocketagy.app.core.storage.ConnectionStore
import com.pocketagy.app.core.storage.PocketAgyDao
import com.pocketagy.app.core.storage.PocketAgyDatabase
import com.pocketagy.app.core.storage.SettingsStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @OptIn(ExperimentalSerializationApi::class)
    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        @ApplicationContext context: Context,
    ): OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir, "http_cache"), 32L * 1024L * 1024L))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideNetworkMonitor(
        @ApplicationContext context: Context,
    ): NetworkMonitor = NetworkMonitor(context = context)

    @Provides
    @Singleton
    fun provideBridgeApiClient(
        httpClient: OkHttpClient,
        json: Json,
    ): BridgeApiClient = BridgeApiClient(httpClient = httpClient, json = json)

    @Provides
    @Singleton
    fun provideBridgeWebSocket(
        httpClient: OkHttpClient,
        json: Json,
    ): BridgeWebSocket = BridgeWebSocket(httpClient = httpClient, json = json)

    @Provides
    @Singleton
    fun provideTokenCipher(): TokenCipher = TokenCipher()

    @Provides
    @Singleton
    fun provideConnectionStore(
        @ApplicationContext context: Context,
        tokenCipher: TokenCipher,
        json: Json,
    ): ConnectionStore = ConnectionStore(context = context, tokenCipher = tokenCipher, json = json)

    @Provides
    @Singleton
    fun provideSettingsStore(
        @ApplicationContext context: Context,
    ): SettingsStore = SettingsStore(context = context)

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

    @Provides
    @Singleton
    fun provideDao(db: PocketAgyDatabase): PocketAgyDao = db.dao()

    @Provides
    @Singleton
    fun provideAkagiTimerDatabase(
        @ApplicationContext context: Context,
    ): AkagiTimerDatabase = Room.databaseBuilder(
        context,
        AkagiTimerDatabase::class.java,
        "akagi_timers.db",
    ).build()

    @Provides
    @Singleton
    fun provideAkagiTimerDao(db: AkagiTimerDatabase): AkagiTimerDao = db.timerDao()

    @Provides
    @Singleton
    fun provideAkagiAlarmScheduler(
        @ApplicationContext context: Context,
    ): AkagiAlarmScheduler = AkagiAlarmScheduler(context = context)
}
