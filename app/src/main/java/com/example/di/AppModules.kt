package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.core.proxy.DefaultVpnBypassSocketFactory
import com.example.core.proxy.LibboxRuntime
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.RealLibboxRuntime
import com.example.core.proxy.SingBoxProxyCore
import com.example.core.proxy.VpnBypassSocketFactory
import com.example.vpn.AndroidTileStateUpdater
import com.example.vpn.AndroidVpnServiceController
import com.example.vpn.AndroidWidgetStateUpdater
import com.example.vpn.TileStateUpdater
import com.example.vpn.VpnServiceController
import com.example.vpn.WidgetStateUpdater
import com.example.data.collector.CachedIpCountryResolver
import com.example.data.collector.ContentResolverFileUriReader
import com.example.data.collector.FileUriReader
import com.example.data.collector.HttpFetcher
import com.example.data.collector.OkHttpFetcher
import com.example.data.collector.RedirectLimitInterceptor
import com.example.data.local.DatabaseMigrations
import com.example.data.local.ProxyPulseDatabase
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.IpGeolocationCacheDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.RemovedConfigTombstoneDao
import com.example.data.local.dao.TelegramProxyDao
import com.example.data.local.dao.TestResultDao
import com.example.data.testing.AndroidNetworkMeteredChecker
import com.example.data.testing.AndroidValidatedNetworkChecker
import com.example.data.testing.BaselineChecker
import com.example.data.testing.DefaultOkHttpProxiedProbeTransport
import com.example.data.testing.DefaultStage1NetworkProber
import com.example.data.testing.NetworkMeteredChecker
import com.example.data.testing.OkHttpBaselineChecker
import com.example.data.testing.ProxiedHttpProbeTransport
import com.example.data.testing.Stage1NetworkProber
import com.example.data.testing.ValidatedNetworkChecker
import com.example.domain.collector.IpCountryResolver
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ProxyPulseDatabase {
        return Room.databaseBuilder(
            context,
            ProxyPulseDatabase::class.java,
            "proxypulse.db"
        )
            .addMigrations(
                DatabaseMigrations.MIGRATION_1_2,
                DatabaseMigrations.MIGRATION_2_3,
                DatabaseMigrations.MIGRATION_3_4
            )
            .build()
    }

    @Provides
    fun provideProxyConfigDao(db: ProxyPulseDatabase): ProxyConfigDao = db.proxyConfigDao()

    @Provides
    fun provideConfigSourceDao(db: ProxyPulseDatabase): ConfigSourceDao = db.configSourceDao()

    @Provides
    fun provideTestResultDao(db: ProxyPulseDatabase): TestResultDao = db.testResultDao()

    @Provides
    fun provideRemovedConfigTombstoneDao(db: ProxyPulseDatabase): RemovedConfigTombstoneDao =
        db.removedConfigTombstoneDao()

    @Provides
    fun provideTelegramProxyDao(db: ProxyPulseDatabase): TelegramProxyDao = db.telegramProxyDao()

    @Provides
    fun provideIpGeolocationCacheDao(db: ProxyPulseDatabase): IpGeolocationCacheDao =
        db.ipGeolocationCacheDao()
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(RedirectLimitInterceptor(RedirectLimitInterceptor.DEFAULT_MAX_REDIRECTS))
            .retryOnConnectionFailure(true)
            .build()
    }

    @Provides
    @Singleton
    fun provideIpCountryResolver(
        cacheDao: IpGeolocationCacheDao,
        baseOkHttpClient: OkHttpClient
    ): IpCountryResolver = CachedIpCountryResolver(cacheDao, baseOkHttpClient)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CoreModule {

    @Binds
    @Singleton
    abstract fun bindLibboxRuntime(impl: RealLibboxRuntime): LibboxRuntime

    @Binds
    @Singleton
    abstract fun bindProxyCore(impl: SingBoxProxyCore): ProxyCore

    @Binds
    @Singleton
    abstract fun bindVpnServiceController(impl: AndroidVpnServiceController): VpnServiceController

    @Binds
    @Singleton
    abstract fun bindTileStateUpdater(impl: AndroidTileStateUpdater): TileStateUpdater

    @Binds
    @Singleton
    abstract fun bindWidgetStateUpdater(impl: AndroidWidgetStateUpdater): WidgetStateUpdater

    @Binds
    @Singleton
    abstract fun bindHttpFetcher(impl: OkHttpFetcher): HttpFetcher

    @Binds
    @Singleton
    abstract fun bindFileUriReader(impl: ContentResolverFileUriReader): FileUriReader

    @Binds
    @Singleton
    abstract fun bindVpnBypassSocketFactory(impl: DefaultVpnBypassSocketFactory): VpnBypassSocketFactory

    @Binds
    @Singleton
    abstract fun bindBaselineChecker(impl: OkHttpBaselineChecker): BaselineChecker

    @Binds
    @Singleton
    abstract fun bindValidatedNetworkChecker(impl: AndroidValidatedNetworkChecker): ValidatedNetworkChecker

    @Binds
    @Singleton
    abstract fun bindNetworkMeteredChecker(impl: AndroidNetworkMeteredChecker): NetworkMeteredChecker

    @Binds
    @Singleton
    abstract fun bindStage1NetworkProber(impl: DefaultStage1NetworkProber): Stage1NetworkProber

    @Binds
    @Singleton
    abstract fun bindProxiedHttpProbeTransport(
        impl: DefaultOkHttpProxiedProbeTransport
    ): ProxiedHttpProbeTransport
}
