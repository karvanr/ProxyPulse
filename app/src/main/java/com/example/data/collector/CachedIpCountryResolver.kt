package com.example.data.collector

import com.example.data.local.dao.IpGeolocationCacheDao
import com.example.data.local.entity.IpGeolocationCacheEntity
import com.example.domain.collector.IpCountryResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves proxy server hostnames/IPs to ISO 3166-1 alpha-2 host country codes with:
 * - In-memory + Room persistence cache ([IpGeolocationCacheEntity])
 * - Off-main-thread DNS lookup (`InetAddress.getAllByName`) with bounded timeout
 * - Rate-limited HTTPS GeoIP lookup (`https://api.country.is/<ip>`) transmitting ONLY the IP address
 * - Graceful offline/failure fallback returning `null` so the UI displays "Unknown" without crashing.
 */
@Singleton
class CachedIpCountryResolver(
    private val cacheDao: IpGeolocationCacheDao,
    private val httpClient: OkHttpClient,
    private val dnsLookup: (String) -> Array<InetAddress> = { host -> InetAddress.getAllByName(host) },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val minRequestIntervalMs: Long = DEFAULT_RATE_LIMIT_MS
) : IpCountryResolver {

    @Inject
    constructor(
        cacheDao: IpGeolocationCacheDao,
        baseOkHttpClient: OkHttpClient
    ) : this(
        cacheDao = cacheDao,
        httpClient = baseOkHttpClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    )

    private val memoryCache = ConcurrentHashMap<String, String>()
    private val rateLimitMutex = Mutex()
    private var lastRemoteCallMs = 0L
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun resolveCountryCode(serverHostOrIp: String): String? = withContext(Dispatchers.IO) {
        val cleanHost = serverHostOrIp.trim().removePrefix("[").removeSuffix("]")
        if (cleanHost.isEmpty()) return@withContext null

        memoryCache[cleanHost]?.let { cached ->
            return@withContext if (cached == UNKNOWN_CODE) null else cached
        }

        val resolvedIp = resolvePublicIp(cleanHost) ?: return@withContext null

        memoryCache[resolvedIp]?.let { cached ->
            memoryCache[cleanHost] = cached
            return@withContext if (cached == UNKNOWN_CODE) null else cached
        }

        val now = clockMs()
        val dbEntry = runCatching { cacheDao.getByIp(resolvedIp) }.getOrNull()
        if (dbEntry != null) {
            val ttl = if (dbEntry.countryCode == UNKNOWN_CODE) UNKNOWN_CACHE_TTL_MS else CACHE_TTL_MS
            if ((now - dbEntry.resolvedAtMs) < ttl) {
                memoryCache[resolvedIp] = dbEntry.countryCode
                memoryCache[cleanHost] = dbEntry.countryCode
                return@withContext if (dbEntry.countryCode == UNKNOWN_CODE) null else dbEntry.countryCode
            }
        }

        val fetched = fetchCountryCodeRateLimited(resolvedIp)
        val storedCode = fetched ?: UNKNOWN_CODE
        memoryCache[resolvedIp] = storedCode
        memoryCache[cleanHost] = storedCode
        runCatching {
            cacheDao.upsert(
                IpGeolocationCacheEntity(
                    ip = resolvedIp,
                    countryCode = storedCode,
                    resolvedAtMs = now
                )
            )
        }
        fetched
    }

    private suspend fun resolvePublicIp(hostOrIp: String): String? {
        val addresses = withTimeoutOrNull(DNS_TIMEOUT_MS) {
            runCatching { dnsLookup(hostOrIp).toList() }.getOrDefault(emptyList())
        }.orEmpty()
        val publicAddr = addresses.firstOrNull { addr ->
            !addr.isAnyLocalAddress &&
                !addr.isLoopbackAddress &&
                !addr.isLinkLocalAddress &&
                !addr.isSiteLocalAddress &&
                !addr.isMulticastAddress
        } ?: return null
        return publicAddr.hostAddress
    }

    private suspend fun fetchCountryCodeRateLimited(ip: String): String? {
        return rateLimitMutex.withLock {
            val now = clockMs()
            val waitMs = (lastRemoteCallMs + minRequestIntervalMs) - now
            if (waitMs > 0L) {
                delay(waitMs)
            }
            lastRemoteCallMs = clockMs()
            fetchFromCountryIs(ip)
        }
    }

    private fun fetchFromCountryIs(ip: String): String? {
        val request = Request.Builder()
            .url("https://api.country.is/$ip")
            .header("Accept", "application/json")
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string()?.takeIf { it.isNotBlank() } ?: return@use null
                val code = json.parseToJsonElement(body)
                    .jsonObject["country"]
                    ?.jsonPrimitive
                    ?.content
                    ?.trim()
                    ?.uppercase(Locale.ROOT)
                    ?: return@use null
                if (code.length == 2 && code[0].isLetter() && code[1].isLetter() && code != UNKNOWN_CODE) {
                    code
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    companion object {
        const val UNKNOWN_CODE = "UN"
        const val DNS_TIMEOUT_MS = 1_500L
        const val DEFAULT_RATE_LIMIT_MS = 120L
        const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        const val UNKNOWN_CACHE_TTL_MS = 60L * 60L * 1000L
    }
}
