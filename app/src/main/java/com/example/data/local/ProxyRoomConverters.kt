package com.example.data.local

import androidx.room.TypeConverter
import com.example.domain.model.ConfigRiskLevel
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.SourceType
import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestStage
import com.example.domain.model.VerificationStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ProxyRoomConverters {

    private val json = Json { ignoreUnknownKeys = true }

    @TypeConverter
    fun fromStringList(value: List<String>): String = json.encodeToString(value)

    @TypeConverter
    fun toStringList(value: String): List<String> =
        if (value.isBlank()) emptyList() else json.decodeFromString(value)

    @TypeConverter
    fun fromStringMap(value: Map<String, String>): String = json.encodeToString(value)

    @TypeConverter
    fun toStringMap(value: String): Map<String, String> =
        if (value.isBlank()) emptyMap() else json.decodeFromString(value)

    @TypeConverter
    fun fromProtocol(value: ProxyProtocol): String = value.name

    @TypeConverter
    fun toProtocol(value: String): ProxyProtocol = ProxyProtocol.valueOf(value)

    @TypeConverter
    fun fromSecurity(value: SecurityType): String = value.name

    @TypeConverter
    fun toSecurity(value: String): SecurityType = SecurityType.valueOf(value)

    @TypeConverter
    fun fromRisk(value: ConfigRiskLevel): String = value.name

    @TypeConverter
    fun toRisk(value: String): ConfigRiskLevel = ConfigRiskLevel.valueOf(value)

    @TypeConverter
    fun fromSourceType(value: SourceType): String = value.name

    @TypeConverter
    fun toSourceType(value: String): SourceType = SourceType.valueOf(value)

    @TypeConverter
    fun fromTestStage(value: TestStage): String = value.name

    @TypeConverter
    fun toTestStage(value: String): TestStage = TestStage.valueOf(value)

    @TypeConverter
    fun fromTestOutcomeStatus(value: TestOutcomeStatus): String = value.name

    @TypeConverter
    fun toTestOutcomeStatus(value: String): TestOutcomeStatus = TestOutcomeStatus.valueOf(value)

    @TypeConverter
    fun fromVerificationStatus(value: VerificationStatus): String = value.name

    @TypeConverter
    fun toVerificationStatus(value: String): VerificationStatus =
        runCatching { VerificationStatus.valueOf(value) }.getOrDefault(VerificationStatus.UNTESTED)
}
