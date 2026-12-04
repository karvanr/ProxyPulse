package com.example.data.local.mapper

import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.TelegramProxyEntity
import com.example.data.local.entity.TestResultEntity
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyConfig
import com.example.domain.model.TelegramProxy
import com.example.domain.model.TestResult
import com.example.domain.model.TransportType

fun ProxyConfigEntity.toDomain(): ProxyConfig = ProxyConfig(
    id = id,
    normalizedHash = normalizedHash,
    protocol = protocol,
    server = server,
    port = port,
    credential = credential,
    method = method,
    transport = TransportType.fromWire(transport),
    security = security,
    sni = sni,
    host = host,
    path = path,
    serviceName = serviceName,
    fingerprint = fingerprint,
    publicKey = publicKey,
    shortId = shortId,
    spiderX = spiderX,
    flow = flow,
    alpn = alpn,
    allowInsecure = allowInsecure,
    encryption = encryption,
    headerType = headerType,
    alterId = alterId,
    obfs = obfs,
    obfsPassword = obfsPassword,
    upMbps = upMbps,
    downMbps = downMbps,
    congestionControl = congestionControl,
    udpRelayMode = udpRelayMode,
    remark = remark,
    countryCode = countryCode,
    countryFlag = countryFlag,
    sourceId = sourceId,
    sourceName = sourceName,
    rawUri = rawUri,
    discoveredAtMs = discoveredAtMs,
    lastTestedAtMs = lastTestedAtMs,
    lastLatencyMs = lastLatencyMs,
    lastDownloadSpeedMbps = lastDownloadSpeedMbps,
    lastUploadSpeedMbps = lastUploadSpeedMbps,
    packetLossPercent = packetLossPercent,
    verificationStatus = verificationStatus,
    hostCountryCode = hostCountryCode ?: countryCode,
    hostCountryFlag = hostCountryFlag ?: countryFlag,
    exitCountryCode = exitCountryCode,
    exitCountryFlag = exitCountryFlag,
    consecutiveFailures = consecutiveFailures,
    lastCountedFailureAtMs = lastCountedFailureAtMs,
    healthScore = healthScore,
    isFavorite = isFavorite,
    isEnabled = isEnabled,
    riskLevel = riskLevel,
    extraParams = extraParams
)

fun ProxyConfig.toEntity(): ProxyConfigEntity = ProxyConfigEntity(
    id = id,
    normalizedHash = normalizedHash,
    protocol = protocol,
    server = server,
    port = port,
    credential = credential,
    method = method,
    transport = transport.wireValue,
    security = security,
    sni = sni,
    host = host,
    path = path,
    serviceName = serviceName,
    fingerprint = fingerprint,
    publicKey = publicKey,
    shortId = shortId,
    spiderX = spiderX,
    flow = flow,
    alpn = alpn,
    allowInsecure = allowInsecure,
    encryption = encryption,
    headerType = headerType,
    alterId = alterId,
    obfs = obfs,
    obfsPassword = obfsPassword,
    upMbps = upMbps,
    downMbps = downMbps,
    congestionControl = congestionControl,
    udpRelayMode = udpRelayMode,
    remark = remark,
    countryCode = countryCode,
    countryFlag = countryFlag,
    sourceId = sourceId,
    sourceName = sourceName,
    rawUri = rawUri,
    discoveredAtMs = discoveredAtMs,
    lastTestedAtMs = lastTestedAtMs,
    lastLatencyMs = lastLatencyMs,
    lastDownloadSpeedMbps = lastDownloadSpeedMbps,
    lastUploadSpeedMbps = lastUploadSpeedMbps,
    packetLossPercent = packetLossPercent,
    verificationStatus = verificationStatus,
    hostCountryCode = hostCountryCode,
    hostCountryFlag = hostCountryFlag,
    exitCountryCode = exitCountryCode,
    exitCountryFlag = exitCountryFlag,
    consecutiveFailures = consecutiveFailures,
    lastCountedFailureAtMs = lastCountedFailureAtMs,
    healthScore = healthScore,
    isFavorite = isFavorite,
    isEnabled = isEnabled,
    riskLevel = riskLevel,
    extraParams = extraParams
)

fun ConfigSourceEntity.toDomain(): ConfigSource = ConfigSource(
    id = id,
    name = name,
    type = type,
    location = location,
    isEnabled = isEnabled,
    isBuiltIn = isBuiltIn,
    builtInGroup = builtInGroup,
    telegramMaxPages = telegramMaxPages,
    telegramRecentLimit = telegramRecentLimit,
    lastUpdatedAtMs = lastUpdatedAtMs,
    lastFoundCount = lastFoundCount,
    lastError = lastError,
    createdAtMs = createdAtMs
)

fun ConfigSource.toEntity(): ConfigSourceEntity = ConfigSourceEntity(
    id = id,
    name = name,
    type = type,
    location = location,
    isEnabled = isEnabled,
    isBuiltIn = isBuiltIn,
    builtInGroup = builtInGroup,
    telegramMaxPages = telegramMaxPages,
    telegramRecentLimit = telegramRecentLimit,
    lastUpdatedAtMs = lastUpdatedAtMs,
    lastFoundCount = lastFoundCount,
    lastError = lastError,
    createdAtMs = createdAtMs
)

fun TestResultEntity.toDomain(): TestResult = TestResult(
    id = id,
    configId = configId,
    testedAtMs = testedAtMs,
    stage = stage,
    success = success,
    latencyMs = latencyMs,
    downloadSpeedMbps = downloadSpeedMbps,
    uploadSpeedMbps = uploadSpeedMbps,
    packetLossPercent = packetLossPercent,
    errorCode = errorCode,
    outcome = outcome,
    baselinePassed = baselinePassed
)

fun TestResult.toEntity(): TestResultEntity = TestResultEntity(
    id = id,
    configId = configId,
    testedAtMs = testedAtMs,
    stage = stage,
    success = success,
    latencyMs = latencyMs,
    downloadSpeedMbps = downloadSpeedMbps,
    uploadSpeedMbps = uploadSpeedMbps,
    packetLossPercent = packetLossPercent,
    errorCode = errorCode,
    outcome = outcome,
    baselinePassed = baselinePassed
)

fun TelegramProxyEntity.toDomain(): TelegramProxy = TelegramProxy(
    id = id,
    normalizedHash = normalizedHash,
    server = server,
    port = port,
    secret = secret,
    remark = remark,
    sourceId = sourceId,
    sourceName = sourceName,
    discoveredAtMs = discoveredAtMs,
    lastCheckedAtMs = lastCheckedAtMs,
    lastLatencyMs = lastLatencyMs,
    isReachable = isReachable,
    rawUri = rawUri
)

fun TelegramProxy.toEntity(): TelegramProxyEntity = TelegramProxyEntity(
    id = id,
    normalizedHash = normalizedHash,
    server = server,
    port = port,
    secret = secret,
    remark = remark,
    sourceId = sourceId,
    sourceName = sourceName,
    discoveredAtMs = discoveredAtMs,
    lastCheckedAtMs = lastCheckedAtMs,
    lastLatencyMs = lastLatencyMs,
    isReachable = isReachable,
    rawUri = rawUri
)
