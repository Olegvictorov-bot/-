package ru.metrolog.scanner.domain.rules

enum class AuditSeverity {
    INFO,
    WARNING,
    CRITICAL
}

data class AuditFinding(
    val code: String,
    val title: String,
    val details: String,
    val severity: AuditSeverity
)

data class GrsiEntry(
    val regNumber: String,
    val title: String,
    val notation: String,
    val regYear: Int?,
    val validFromYear: Int?,
    val validUntilYear: Int?,
    val mpiSummary: String? = null,
    val mpTitle: String? = null,
    val cardUrl: String,
    val otPdfUrl: String?,
    val mpPdfUrl: String?
)

data class ArshinRecordSummary(
    val vriId: String,
    val regNumber: String?,
    val verificationDate: String?,
    val validUntil: String?,
    val isApplicable: Boolean,
    val orgTitle: String?,
    val docNumber: String?,
    val isShortScope: Boolean = false,
    val briefNotes: String? = null,
    val etalons: List<String> = emptyList(),
    val expectedMpiMonths: Int? = null
)

object MetrologyAuditEngine {

    fun selectBestGrsiForYear(entries: List<GrsiEntry>, manufactureYear: Int?): GrsiEntry? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) return entries.first()
        if (manufactureYear == null) return entries.first()

        val activeForYear = entries.filter { entry ->
            val fromOk = entry.validFromYear?.let { manufactureYear >= it } ?: true
            val untilOk = entry.validUntilYear?.let { manufactureYear <= it } ?: true
            fromOk && untilOk
        }
        if (activeForYear.isNotEmpty()) {
            return activeForYear.maxByOrNull { it.regYear ?: 0 }
        }
        return entries.filter { (it.regYear ?: 0) <= manufactureYear }
            .maxByOrNull { it.regYear ?: 0 }
            ?: entries.first()
    }

    fun checkManufactureAgainstGrsi(grsi: GrsiEntry?, manufactureYear: Int?): AuditFinding? {
        if (grsi == null || manufactureYear == null) return null
        val untilYear = grsi.validUntilYear ?: return null
        if (manufactureYear > untilYear) {
            return AuditFinding(
                code = "GRSI_EXPIRED_AT_MFG",
                title = "Выпуск позже срока действия свидетельства ГРСИ",
                details = "Год выпуска СИ ($manufactureYear) превышает срок действия свидетельства по № ${grsi.regNumber} (до $untilYear г.).",
                severity = AuditSeverity.CRITICAL
            )
        }
        return null
    }

    fun auditRecord(
        selectedGrsi: GrsiEntry?,
        manufactureYear: Int?,
        record: ArshinRecordSummary,
        isOutsideFgorei: Boolean = false
    ): List<AuditFinding> {
        if (isOutsideFgorei) return emptyList()
        val findings = mutableListOf<AuditFinding>()

        if (!record.isApplicable) {
            findings += AuditFinding(
                code = "NOT_APPLICABLE",
                title = "СИ признано непригодным (извещение о непригодности)",
                details = "По данным записи во ФГИС «Аршин» результат поверки — непригоден к применению.",
                severity = AuditSeverity.CRITICAL
            )
        }

        val yearFinding = checkManufactureAgainstGrsi(selectedGrsi, manufactureYear)
        if (yearFinding != null) {
            findings += yearFinding
        }

        if (selectedGrsi != null && !record.regNumber.isNullOrBlank()) {
            val expectedClean = selectedGrsi.regNumber.trim()
            val actualClean = record.regNumber.trim()
            if (!actualClean.equals(expectedClean, ignoreCase = true)) {
                findings += AuditFinding(
                    code = "GRSI_MISMATCH",
                    title = "Несовпадение номера ГРСИ в записи и выбранном реестре",
                    details = "В записи указан № $actualClean вместо выбранного № $expectedClean.",
                    severity = AuditSeverity.WARNING
                )
            }
        }

        if (record.isShortScope) {
            findings += AuditFinding(
                code = "SHORT_SCOPE",
                title = "Поверка выполнена в сокращённом объёме",
                details = record.briefNotes?.takeIf { it.isNotBlank() }
                    ?: "В карточке записи отмечен сокращённый объём поверки — проверьте поверенные каналы/диапазоны.",
                severity = AuditSeverity.WARNING
            )
        }

        if (record.etalons.isEmpty()) {
            findings += AuditFinding(
                code = "NO_ETALONS",
                title = "В записи не указаны эталоны / средства поверки",
                details = "В сведениях о поверке отсутствует перечень применённых эталонов.",
                severity = AuditSeverity.WARNING
            )
        }

        return findings
    }
}
