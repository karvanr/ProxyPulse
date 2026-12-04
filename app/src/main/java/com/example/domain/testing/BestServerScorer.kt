package com.example.domain.testing

import com.example.core.proxy.SingBoxConfigBuilder
import com.example.data.preferences.UserSettings
import com.example.domain.model.ProxyConfig
import com.example.domain.model.VerificationStatus
import java.util.Locale
import kotlin.math.roundToInt

data class ScoredServerCandidate(
    val config: ProxyConfig,
    val compositeScore: Int,
    val latencyComponent: Int?,
    val downloadComponent: Int?,
    val uploadComponent: Int?,
    val packetLossComponent: Int?,
    val stabilityComponent: Int,
    val preferredMatchBonus: Int,
    val reasonSummary: String
)

/**
 * Ranks eligible verified VPN configs using multi-factor weighted scoring across real measured
 * metrics (never fabricating missing measurements).
 *
 * Excludes:
 * - Disabled or structurally incompatible configs (e.g. SSR, XHTTP/KCP)
 * - Untested configs, failed configs, and TCP-only [VerificationStatus.REACHABLE] configs
 * - Stale test results older than [UserSettings.maxTestResultAgeHours]
 * - Excluded country codes
 * - Configs below [UserSettings.minAcceptableQuality]
 */
object BestServerScorer {

    fun isEligible(
        config: ProxyConfig,
        settings: UserSettings,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!config.isEnabled) return false
        if (!SingBoxConfigBuilder.isConfigEngineCompatible(config)) return false
        if (config.consecutiveFailures > 0) return false
        val verified = config.verificationStatus == VerificationStatus.PROTOCOL_VALID ||
            config.verificationStatus == VerificationStatus.VPN_CONNECTABLE ||
            config.verificationStatus == VerificationStatus.FULLY_TESTED
        if (!verified) return false

        val testedAt = config.lastTestedAtMs ?: return false
        val maxAgeMs = settings.maxTestResultAgeHours.coerceAtLeast(1) * 3_600_000L
        if ((nowMs - testedAt) > maxAgeMs) return false

        val latency = config.lastLatencyMs ?: return false
        if (latency <= 0) return false

        val effectiveCountry = (config.exitCountryCode ?: config.hostCountryCode ?: config.countryCode)
            ?.trim()
            ?.uppercase(Locale.ROOT)
        if (effectiveCountry != null && effectiveCountry in settings.excludedCountries) {
            return false
        }
        return true
    }

    fun rankCandidates(
        configs: List<ProxyConfig>,
        settings: UserSettings,
        nowMs: Long = System.currentTimeMillis()
    ): List<ScoredServerCandidate> {
        val eligible = configs.filter { isEligible(it, settings, nowMs) }
        if (eligible.isEmpty()) return emptyList()

        val scored = eligible.mapNotNull { cfg ->
            val candidate = scoreSingle(cfg, settings)
            if (candidate.compositeScore >= settings.minAcceptableQuality) {
                candidate
            } else {
                null
            }
        }

        return scored.sortedWith(
            compareByDescending<ScoredServerCandidate> { it.compositeScore }
                .thenByDescending { it.preferredMatchBonus }
                .thenByDescending { it.config.healthScore }
                .thenBy { it.config.lastLatencyMs ?: Int.MAX_VALUE }
                .thenBy { it.config.id }
        )
    }

    fun scoreSingle(
        config: ProxyConfig,
        settings: UserSettings
    ): ScoredServerCandidate {
        val latencyVal = config.lastLatencyMs
        val latencyScore = latencyVal?.let { lat ->
            // 50ms -> 100, 2500ms -> 0
            val clamped = lat.coerceIn(50, 2_500)
            (((2_500 - clamped) / 2_450.0) * 100.0).coerceIn(0.0, 100.0)
        }

        val downloadVal = config.lastDownloadSpeedMbps
        val downloadScore = downloadVal?.let { mbps ->
            ((mbps / 50.0).coerceIn(0.0, 1.0) * 100.0)
        }

        val uploadVal = config.lastUploadSpeedMbps
        val uploadScore = uploadVal?.let { mbps ->
            ((mbps / 25.0).coerceIn(0.0, 1.0) * 100.0)
        }

        val packetLossVal = config.packetLossPercent
        val packetLossScore = packetLossVal?.let { loss ->
            (100.0 - loss.coerceIn(0.0, 100.0))
        }

        val stabilityScore = config.healthScore.toDouble().coerceIn(0.0, 100.0)

        var weightedSum = 0.0
        var activeWeightTotal = 0.0

        if (latencyScore != null && settings.weightLatency > 0) {
            weightedSum += latencyScore * settings.weightLatency
            activeWeightTotal += settings.weightLatency
        }
        if (downloadScore != null && settings.weightDownload > 0) {
            weightedSum += downloadScore * settings.weightDownload
            activeWeightTotal += settings.weightDownload
        }
        if (packetLossScore != null && settings.weightPacketLoss > 0) {
            weightedSum += packetLossScore * settings.weightPacketLoss
            activeWeightTotal += settings.weightPacketLoss
        }
        if (settings.weightStability > 0) {
            weightedSum += stabilityScore * settings.weightStability
            activeWeightTotal += settings.weightStability
        }
        if (uploadScore != null && settings.weightUpload > 0) {
            weightedSum += uploadScore * settings.weightUpload
            activeWeightTotal += settings.weightUpload
        }

        val baseScore = if (activeWeightTotal > 0.0) {
            weightedSum / activeWeightTotal
        } else {
            stabilityScore
        }

        val completenessBonus = when (config.verificationStatus) {
            VerificationStatus.FULLY_TESTED,
            VerificationStatus.VPN_CONNECTABLE -> 4.0
            else -> 0.0
        }

        var prefBonus = 0
        if (settings.preferredProtocol != null && config.protocol == settings.preferredProtocol) {
            prefBonus += 6
        }
        val effectiveCountry = (config.exitCountryCode ?: config.hostCountryCode ?: config.countryCode)
            ?.trim()?.uppercase(Locale.ROOT)
        if (effectiveCountry != null && effectiveCountry in settings.preferredCountries) {
            prefBonus += 6
        }

        val finalScore = (baseScore + completenessBonus + prefBonus).roundToInt().coerceIn(0, 100)

        val reasonParts = buildList {
            if (latencyVal != null) add("${latencyVal}ms")
            if (downloadVal != null) add(String.format(Locale.US, "%.1f Mbps down", downloadVal))
            if (uploadVal != null) add(String.format(Locale.US, "%.1f Mbps up", uploadVal))
            if (packetLossVal != null) add(String.format(Locale.US, "%.0f%% loss", packetLossVal))
        }

        return ScoredServerCandidate(
            config = config,
            compositeScore = finalScore,
            latencyComponent = latencyScore?.roundToInt(),
            downloadComponent = downloadScore?.roundToInt(),
            uploadComponent = uploadScore?.roundToInt(),
            packetLossComponent = packetLossScore?.roundToInt(),
            stabilityComponent = stabilityScore.roundToInt(),
            preferredMatchBonus = prefBonus,
            reasonSummary = reasonParts.joinToString(" • ")
        )
    }
}
