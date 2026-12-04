package com.example.data.collector

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import com.example.data.repository.ProxyRepository
import com.example.domain.collector.CollectionError
import com.example.domain.collector.IpCountryResolver
import com.example.domain.collector.ManualImportOutcome
import com.example.domain.model.ProxyConfig
import com.example.domain.model.SourceType
import com.example.domain.parser.CountryFlagDetector
import com.example.domain.parser.ProxyUriParser
import com.example.domain.qr.ProxyExportSanitizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

interface FileUriReader {
    suspend fun readText(uriString: String, maxBytes: Long): Result<String>
}

class PayloadTooLargeException : Exception()

data class ManualImportPreview(
    val rawText: String,
    val sourceLabel: String,
    val newConfigs: List<ProxyConfig>,
    val totalCandidates: Int,
    val alreadyInLibraryCount: Int,
    val batchDuplicateCount: Int,
    val failedCount: Int,
    val detectedSubscriptionUrl: String? = null,
    val containsRedactedPlaceholder: Boolean = false,
    val error: CollectionError? = null
) {
    val totalValidCount: Int get() = newConfigs.size + alreadyInLibraryCount
    val canCommit: Boolean
        get() = error == null && !containsRedactedPlaceholder &&
            (newConfigs.isNotEmpty() || !detectedSubscriptionUrl.isNullOrBlank())
}

@Singleton
class ContentResolverFileUriReader @Inject constructor(
    @ApplicationContext private val context: Context
) : FileUriReader {
    override suspend fun readText(uriString: String, maxBytes: Long): Result<String> = withContext(Dispatchers.IO) {
        try {
            val uri = uriString.toUri()
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val read = stream.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > maxBytes) {
                        return@withContext Result.failure<String>(PayloadTooLargeException())
                    }
                    out.write(buf, 0, read)
                }
                Result.success(String(out.toByteArray(), StandardCharsets.UTF_8))
            } ?: Result.failure(IllegalStateException("Null InputStream"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

/**
 * Handles manual config imports from clipboard/pasted text, QR code payloads (including preview
 * validation + duplicate inspection prior to insertion), and local text files.
 */
@Singleton
class ManualImportHandler @Inject constructor(
    private val fileUriReader: FileUriReader,
    private val proxyRepository: ProxyRepository,
    private val ipCountryResolver: IpCountryResolver
) {

    suspend fun previewImport(
        rawText: String,
        sourceLabel: String = "QR",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ManualImportPreview {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return ManualImportPreview(
                rawText = "",
                sourceLabel = sourceLabel,
                newConfigs = emptyList(),
                totalCandidates = 0,
                alreadyInLibraryCount = 0,
                batchDuplicateCount = 0,
                failedCount = 0,
                error = CollectionError.EmptyPayload
            )
        }

        if (ProxyExportSanitizer.isRedactedPayload(trimmed)) {
            return ManualImportPreview(
                rawText = trimmed,
                sourceLabel = sourceLabel,
                newConfigs = emptyList(),
                totalCandidates = 1,
                alreadyInLibraryCount = 0,
                batchDuplicateCount = 0,
                failedCount = 0,
                containsRedactedPlaceholder = true
            )
        }

        if (ProxyUriParser.extractCandidateUris(trimmed).isEmpty() && isStandaloneHttpUrl(trimmed)) {
            return ManualImportPreview(
                rawText = trimmed,
                sourceLabel = sourceLabel,
                newConfigs = emptyList(),
                totalCandidates = 0,
                alreadyInLibraryCount = 0,
                batchDuplicateCount = 0,
                failedCount = 0,
                detectedSubscriptionUrl = trimmed
            )
        }

        val batch = ProxyUriParser.parseBatch(
            rawInput = trimmed,
            sourceId = null,
            sourceName = sourceLabel,
            discoveredAtMs = discoveredAtMs
        )
        val existingHashes = proxyRepository.getAllNormalizedHashes().toHashSet()
        val (alreadyPresent, brandNew) = batch.configs.partition { it.normalizedHash in existingHashes }

        return ManualImportPreview(
            rawText = trimmed,
            sourceLabel = sourceLabel,
            newConfigs = brandNew,
            totalCandidates = batch.totalCandidates,
            alreadyInLibraryCount = alreadyPresent.size,
            batchDuplicateCount = batch.duplicateCount,
            failedCount = batch.failedCount
        )
    }

    suspend fun commitPreview(
        preview: ManualImportPreview,
        origin: SourceType = SourceType.MANUAL_QR
    ): ManualImportOutcome {
        if (preview.error != null) {
            return ManualImportOutcome(
                configs = emptyList(),
                totalCandidates = preview.totalCandidates,
                newlyAddedCount = 0,
                duplicateCount = preview.alreadyInLibraryCount + preview.batchDuplicateCount,
                failedCount = preview.failedCount,
                error = preview.error
            )
        }
        if (preview.detectedSubscriptionUrl != null && preview.newConfigs.isEmpty()) {
            return ManualImportOutcome(
                configs = emptyList(),
                totalCandidates = 0,
                newlyAddedCount = 0,
                duplicateCount = 0,
                failedCount = 0,
                detectedSubscriptionUrl = preview.detectedSubscriptionUrl
            )
        }
        val enriched = enrichCountriesIfMissing(preview.newConfigs)
        val inserted = proxyRepository.insertConfigsDeduplicated(enriched)
        val duplicates = preview.alreadyInLibraryCount +
            preview.batchDuplicateCount +
            (enriched.size - inserted).coerceAtLeast(0)
        return ManualImportOutcome(
            configs = enriched,
            totalCandidates = preview.totalCandidates,
            newlyAddedCount = inserted,
            duplicateCount = duplicates,
            failedCount = preview.failedCount
        )
    }

    suspend fun importText(
        rawText: String,
        sourceLabel: String = "Manual",
        origin: SourceType = SourceType.MANUAL_CLIPBOARD,
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ManualImportOutcome {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return ManualImportOutcome(
                configs = emptyList(),
                totalCandidates = 0,
                newlyAddedCount = 0,
                duplicateCount = 0,
                failedCount = 0,
                error = CollectionError.EmptyPayload
            )
        }

        // If user scanned/pasted a pure subscription HTTP(S) URL with no proxy scheme markers,
        // surface it so the UI can add & sync it as a subscription source.
        if (ProxyUriParser.extractCandidateUris(trimmed).isEmpty() && isStandaloneHttpUrl(trimmed)) {
            return ManualImportOutcome(
                configs = emptyList(),
                totalCandidates = 0,
                newlyAddedCount = 0,
                duplicateCount = 0,
                failedCount = 0,
                detectedSubscriptionUrl = trimmed
            )
        }

        val batch = ProxyUriParser.parseBatch(
            rawInput = trimmed,
            sourceId = null,
            sourceName = sourceLabel,
            discoveredAtMs = discoveredAtMs
        )
        val enriched = enrichCountriesIfMissing(batch.configs)
        val inserted = proxyRepository.insertConfigsDeduplicated(enriched)
        val totalDupes = batch.duplicateCount + (enriched.size - inserted).coerceAtLeast(0)

        return ManualImportOutcome(
            configs = enriched,
            totalCandidates = batch.totalCandidates,
            newlyAddedCount = inserted,
            duplicateCount = totalDupes,
            failedCount = batch.failedCount
        )
    }

    suspend fun importQrPayload(
        payload: String,
        sourceLabel: String = "QR",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ManualImportOutcome = importText(
        rawText = payload,
        sourceLabel = sourceLabel,
        origin = SourceType.MANUAL_QR,
        discoveredAtMs = discoveredAtMs
    )

    suspend fun importFromFileUri(
        uri: Uri,
        sourceLabel: String = "File",
        maxBytes: Long = MAX_FILE_BYTES,
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ManualImportOutcome = importFromFileUriString(
        uriString = uri.toString(),
        sourceLabel = sourceLabel,
        maxBytes = maxBytes,
        discoveredAtMs = discoveredAtMs
    )

    suspend fun importFromFileUriString(
        uriString: String,
        sourceLabel: String = "File",
        maxBytes: Long = MAX_FILE_BYTES,
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ManualImportOutcome {
        val contentResult = fileUriReader.readText(uriString, maxBytes)
        val rawText = contentResult.getOrElse { err ->
            val mappedErr = if (err is PayloadTooLargeException) {
                CollectionError.PayloadTooLarge
            } else {
                CollectionError.FileReadFailed
            }
            return ManualImportOutcome(
                configs = emptyList(),
                totalCandidates = 0,
                newlyAddedCount = 0,
                duplicateCount = 0,
                failedCount = 0,
                error = mappedErr
            )
        }

        return importText(
            rawText = rawText,
            sourceLabel = sourceLabel,
            origin = SourceType.MANUAL_FILE,
            discoveredAtMs = discoveredAtMs
        )
    }

    private suspend fun enrichCountriesIfMissing(configs: List<ProxyConfig>): List<ProxyConfig> {
        return configs.map { cfg ->
            if (!cfg.countryCode.isNullOrBlank()) {
                if (cfg.hostCountryCode == null) {
                    cfg.copy(hostCountryCode = cfg.countryCode, hostCountryFlag = cfg.countryFlag)
                } else {
                    cfg
                }
            } else if (ipCountryResolver === com.example.domain.collector.NoOpIpCountryResolver) {
                cfg
            } else {
                val resolvedCode = ipCountryResolver.resolveCountryCode(cfg.server)
                val flag = CountryFlagDetector.flagForCountryCode(resolvedCode)
                if (resolvedCode != null && flag != null) {
                    cfg.copy(
                        countryCode = resolvedCode,
                        countryFlag = flag,
                        hostCountryCode = resolvedCode,
                        hostCountryFlag = flag
                    )
                } else {
                    cfg
                }
            }
        }
    }

    private fun isStandaloneHttpUrl(value: String): Boolean {
        if (value.contains('\n') || value.contains(' ')) return false
        return value.startsWith("https://", ignoreCase = true) ||
            value.startsWith("http://", ignoreCase = true)
    }

    companion object {
        const val MAX_FILE_BYTES: Long = 5L * 1024L * 1024L
    }
}
