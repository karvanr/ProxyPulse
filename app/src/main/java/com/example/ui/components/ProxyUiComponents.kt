package com.example.ui.components

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.ContentDirectionText
import com.example.core.i18n.LtrText
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.NumeralsMode
import com.example.domain.collector.CollectionError
import com.example.domain.model.ConfigRiskLevel
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.testing.TestErrorReason
import com.example.ui.theme.LocalPulseColors
import com.example.ui.theme.MonoMetricMediumStyle
import com.example.ui.theme.MonoMetricSmallStyle
import com.example.vpn.VpnErrorReason

@Composable
fun ProtocolBadge(
    protocol: ProxyProtocol,
    modifier: Modifier = Modifier
) {
    val containerColor = when (protocol) {
        ProxyProtocol.VLESS -> MaterialTheme.colorScheme.primaryContainer
        ProxyProtocol.VMESS -> MaterialTheme.colorScheme.secondaryContainer
        ProxyProtocol.TROJAN -> Color(0xFF2B285C)
        ProxyProtocol.SHADOWSOCKS -> Color(0xFF3E2D12)
        ProxyProtocol.SHADOWSOCKSR -> Color(0xFF4A2511)
        ProxyProtocol.HYSTERIA2 -> Color(0xFF103A2D)
        ProxyProtocol.TUIC -> Color(0xFF352147)
        ProxyProtocol.SOCKS5 -> Color(0xFF163547)
    }
    val contentColor = when (protocol) {
        ProxyProtocol.VLESS -> MaterialTheme.colorScheme.onPrimaryContainer
        ProxyProtocol.VMESS -> MaterialTheme.colorScheme.onSecondaryContainer
        ProxyProtocol.TROJAN -> Color(0xFFC7C4FF)
        ProxyProtocol.SHADOWSOCKS -> Color(0xFFFCD34D)
        ProxyProtocol.SHADOWSOCKSR -> Color(0xFFFDBA74)
        ProxyProtocol.HYSTERIA2 -> Color(0xFF6EE7B7)
        ProxyProtocol.TUIC -> Color(0xFFE9D5FF)
        ProxyProtocol.SOCKS5 -> Color(0xFF7DD3FC)
    }

    Surface(
        modifier = modifier,
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        LtrText(
            text = protocol.badgeLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun VerificationStatusBadge(
    status: com.example.domain.model.VerificationStatus,
    modifier: Modifier = Modifier
) {
    val pulse = LocalPulseColors.current
    val (bg, fg, labelRes) = when (status) {
        com.example.domain.model.VerificationStatus.UNTESTED -> Triple(
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
            R.string.verif_untested
        )
        com.example.domain.model.VerificationStatus.REACHABLE -> Triple(
            pulse.warningContainer,
            pulse.onWarningContainer,
            R.string.verif_reachable
        )
        com.example.domain.model.VerificationStatus.PROTOCOL_VALID -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            R.string.verif_protocol_valid
        )
        com.example.domain.model.VerificationStatus.VPN_CONNECTABLE -> Triple(
            pulse.healthyContainer,
            pulse.onHealthyContainer,
            R.string.verif_vpn_connectable
        )
        com.example.domain.model.VerificationStatus.FULLY_TESTED -> Triple(
            pulse.healthyContainer,
            pulse.onHealthyContainer,
            R.string.verif_fully_tested
        )
        com.example.domain.model.VerificationStatus.FAILED -> Triple(
            pulse.dangerContainer,
            pulse.onDangerContainer,
            R.string.verif_failed
        )
    }
    Surface(
        modifier = modifier,
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun ServerLocationSummary(
    config: ProxyConfig,
    appLocale: java.util.Locale,
    modifier: Modifier = Modifier
) {
    val hostCode = config.hostCountryCode ?: config.countryCode
    val hostFlag = config.hostCountryFlag ?: config.countryFlag
    val hostName = com.example.domain.parser.CountryFlagDetector.displayCountryName(hostCode, appLocale)
        ?: stringResource(R.string.common_unknown)
    val hostText = if (!hostFlag.isNullOrBlank()) "$hostFlag $hostName" else hostName

    val exitCode = config.exitCountryCode
    val exitText = if (!exitCode.isNullOrBlank()) {
        val flag = config.exitCountryFlag ?: com.example.domain.parser.CountryFlagDetector.flagForCountryCode(exitCode)
        val name = com.example.domain.parser.CountryFlagDetector.displayCountryName(exitCode, appLocale) ?: exitCode
        if (!flag.isNullOrBlank()) "$flag $name" else name
    } else {
        stringResource(R.string.location_exit_unverified)
    }

    Text(
        text = stringResource(R.string.location_host_and_exit_summary, hostText, exitText),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
fun RiskBadge(
    riskLevel: ConfigRiskLevel,
    modifier: Modifier = Modifier
) {
    val pulse = LocalPulseColors.current
    val (bg, fg, icon, textRes) = when (riskLevel) {
        ConfigRiskLevel.PUBLIC_TLS_WARNING -> Quad(
            pulse.healthyContainer,
            pulse.onHealthyContainer,
            Icons.Rounded.Lock,
            R.string.risk_public_tls
        )
        ConfigRiskLevel.INSECURE_TLS -> Quad(
            pulse.warningContainer,
            pulse.onWarningContainer,
            Icons.Rounded.WarningAmber,
            R.string.risk_insecure_tls
        )
        ConfigRiskLevel.PUBLIC_UNENCRYPTED_WARNING -> Quad(
            pulse.dangerContainer,
            pulse.onDangerContainer,
            Icons.Rounded.LockOpen,
            R.string.risk_unencrypted
        )
    }
    Surface(
        modifier = modifier,
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = stringResource(textRes),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun HealthScorePill(
    score: Int,
    lastTestedAtMs: Long?,
    language: AppLanguage,
    numeralsMode: NumeralsMode,
    modifier: Modifier = Modifier
) {
    val pulse = LocalPulseColors.current
    if (lastTestedAtMs == null && score == 0) {
        Surface(
            modifier = modifier,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = RoundedCornerShape(8.dp)
        ) {
            Text(
                text = stringResource(R.string.servers_untested),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        return
    }

    val (bg, fg) = when {
        score >= 70 -> pulse.healthyContainer to pulse.onHealthyContainer
        score >= 40 -> pulse.warningContainer to pulse.onWarningContainer
        else -> pulse.dangerContainer to pulse.onDangerContainer
    }
    val formattedScore = NumberFormatter.formatInteger(score.toLong(), language, numeralsMode)

    Surface(
        modifier = modifier,
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = stringResource(R.string.servers_health_score, formattedScore),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun LatencyBadge(
    latencyMs: Int?,
    modifier: Modifier = Modifier
) {
    val pulse = LocalPulseColors.current
    if (latencyMs == null) return
    val color = when {
        latencyMs <= 200 -> pulse.healthy
        latencyMs <= 600 -> pulse.warning
        else -> pulse.danger
    }
    LtrText(
        text = NumberFormatter.formatLatencyMs(latencyMs),
        style = MonoMetricSmallStyle,
        color = color,
        modifier = modifier
    )
}

@Composable
fun ServerTitleRow(
    config: ProxyConfig,
    modifier: Modifier = Modifier
) {
    val flag = config.countryFlag?.takeIf { it.isNotBlank() }
    val title = config.remark.ifBlank { "${config.server}:${config.port}" }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (flag != null) {
            Text(
                text = flag,
                style = MaterialTheme.typography.titleMedium
            )
        }
        ContentDirectionText(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

@Composable
fun EmptyStateCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Button(onClick = onAction) {
                    Text(text = actionLabel)
                }
            }
        }
    }
}

@Composable
fun EndpointAddressRow(
    server: String,
    port: Int,
    countryName: String?,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        LtrText(
            text = "$server:$port",
            style = MonoMetricMediumStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (!countryName.isNullOrBlank()) {
            Text(
                text = "•",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = countryName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

fun formatDurationHms(elapsedMs: Long): String {
    val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return String.format(java.util.Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
}

fun formatVpnError(context: Context, reason: VpnErrorReason): String {
    val resId = when (reason) {
        VpnErrorReason.PERMISSION_REQUIRED -> R.string.vpn_error_permission
        VpnErrorReason.CORE_UNAVAILABLE -> R.string.vpn_error_core
        VpnErrorReason.CONFIG_INVALID -> R.string.vpn_error_config_invalid
        VpnErrorReason.START_FAILED -> R.string.vpn_error_start_failed
        VpnErrorReason.TUN_OPEN_FAILED -> R.string.vpn_error_tun_open
        VpnErrorReason.NO_VALID_CONFIG -> R.string.vpn_error_no_valid_config
    }
    return context.getString(resId)
}

fun formatTestErrorCode(context: Context, errorCode: String?): String {
    if (errorCode.isNullOrBlank() || errorCode == TestErrorReason.NONE.code) return ""
    val resId = when (errorCode) {
        TestErrorReason.DNS_FAILED.code -> R.string.test_err_dns
        TestErrorReason.TCP_TIMEOUT.code -> R.string.test_err_tcp_timeout
        TestErrorReason.TCP_REFUSED.code -> R.string.test_err_tcp_refused
        TestErrorReason.TLS_HANDSHAKE_FAILED.code -> R.string.test_err_tls
        TestErrorReason.CONFIG_INVALID.code -> R.string.test_err_config_invalid
        TestErrorReason.CORE_START_FAILED.code -> R.string.test_err_core_start
        TestErrorReason.HTTP_PROBE_FAILED.code -> R.string.test_err_http_probe
        TestErrorReason.HTTP_STATUS_UNEXPECTED.code -> R.string.test_err_http_status
        TestErrorReason.SPEED_TEST_FAILED.code -> R.string.test_err_speed
        TestErrorReason.NO_NETWORK.code -> R.string.test_err_no_network
        TestErrorReason.CORE_UNAVAILABLE.code -> R.string.test_err_core_unavailable
        TestErrorReason.CANCELLED.code -> R.string.test_err_cancelled
        else -> return errorCode
    }
    return context.getString(resId)
}

fun formatCollectionError(context: Context, error: CollectionError): String {
    return when (error) {
        CollectionError.InvalidSourceLocation -> context.getString(R.string.col_err_invalid_location)
        CollectionError.CleartextHttpNotAllowed -> context.getString(R.string.col_err_cleartext_http)
        CollectionError.TooManyRedirects -> context.getString(R.string.col_err_too_many_redirects)
        is CollectionError.HttpStatus -> context.getString(R.string.col_err_http_status, error.code.toString())
        CollectionError.NetworkTimeout -> context.getString(R.string.col_err_timeout)
        is CollectionError.NetworkIo -> context.getString(R.string.col_err_network_io, error.summary)
        CollectionError.PayloadTooLarge -> context.getString(R.string.col_err_payload_too_large)
        CollectionError.EmptyPayload -> context.getString(R.string.col_err_empty_payload)
        CollectionError.FileReadFailed -> context.getString(R.string.col_err_file_read)
        CollectionError.Cancelled -> context.getString(R.string.col_err_cancelled)
    }
}

fun formatSourceErrorLogCode(context: Context, errorCode: String): String {
    return when {
        errorCode == "invalid_location" -> context.getString(R.string.col_err_invalid_location)
        errorCode == "cleartext_http_blocked" -> context.getString(R.string.col_err_cleartext_http)
        errorCode == "too_many_redirects" -> context.getString(R.string.col_err_too_many_redirects)
        errorCode.startsWith("http_") ->
            context.getString(R.string.col_err_http_status, errorCode.removePrefix("http_"))
        errorCode == "timeout" -> context.getString(R.string.col_err_timeout)
        errorCode.startsWith("io_error:") ->
            context.getString(R.string.col_err_network_io, errorCode.removePrefix("io_error:"))
        errorCode == "payload_too_large" -> context.getString(R.string.col_err_payload_too_large)
        errorCode == "empty_payload" -> context.getString(R.string.col_err_empty_payload)
        errorCode == "file_read_failed" -> context.getString(R.string.col_err_file_read)
        errorCode == "cancelled" -> context.getString(R.string.col_err_cancelled)
        else -> errorCode
    }
}

private data class Quad<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
