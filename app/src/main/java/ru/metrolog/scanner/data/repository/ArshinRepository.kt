package ru.metrolog.scanner.data.repository

import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.data.local.entity.ArshinResultEntity
import ru.metrolog.scanner.data.local.entity.ArshinSyncStatus
import ru.metrolog.scanner.data.local.entity.InspectionItemEntity
import ru.metrolog.scanner.data.local.entity.VerificationVerdict
import ru.metrolog.scanner.data.remote.ArshinApiService
import ru.metrolog.scanner.data.remote.dto.ArshinVriDoc
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

sealed interface ArshinCheckOutcome {
    data class FoundHistory(
        val latestResult: ArshinResultEntity,
        val verdict: VerificationVerdict,
        val allRecords: List<ArshinVriDoc>
    ) : ArshinCheckOutcome

    data class FoundMultiple(val candidates: List<ArshinVriDoc>) : ArshinCheckOutcome
    data object NotFound : ArshinCheckOutcome
    data class Error(val message: String) : ArshinCheckOutcome
}

/** Card from the FGIS "Arshin" register with fields used by the UI. */
data class GrsiRegistryInfo(
    val regNumber: String,
    val regYear: Int?,
    val notation: String,
    val validUntil: String? = null,
    val title: String,
    val mpiText: String? = null,
    val mpTitle: String? = null,
    val otPdfUrl: String? = null,
    val mpPdfUrl: String? = null
)

class ArshinRepository(
    private val api: ArshinApiService,
    private val dao: InspectionDao
) {

    suspend fun searchGrsiByModel(model: String): List<GrsiRegistryInfo> {
        if (model.isBlank()) return emptyList()

        val clean = model.trim()
        val escaped = escapeSolr(clean)

        return try {
            val response = api.searchVerificationRecords(
                filterQueries = listOf("mi.modification:\"$escaped\""),
                query = "*:*",
                rows = 100
            )

            val docs = if (response.isSuccessful) {
                response.body()?.response?.docs.orEmpty()
            } else {
                api.searchVerificationRecords(
                    filterQueries = listOf("mi.modification:*${escaped}*"),
                    query = "*:*",
                    rows = 100
                ).body()?.response?.docs.orEmpty()
            }

            docs.asSequence()
                .filter { !it.mitNumber.isNullOrBlank() }
                .distinctBy { it.mitNumber }
                .map { doc ->
                    val verificationYear = parseDate(doc.verificationDateRaw)?.let { yearFromMillis(it) }
                    GrsiRegistryInfo(
                        regNumber = doc.mitNumber!!.trim(),
                        regYear = verificationYear,
                        notation = doc.mitNotation?.trim().orEmpty().ifBlank { clean },
                        validUntil = doc.validDateRaw?.take(10)?.let(::formatRussianDate),
                        title = doc.mitTitle?.trim().orEmpty().ifBlank { clean }
                    )
                }
                .sortedWith(compareByDescending<GrsiRegistryInfo> { it.regYear ?: 0 }.thenBy { it.regNumber })
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun verifyAndSaveInstrument(
        item: InspectionItemEntity,
        grsiNumber: String? = null
    ): ArshinCheckOutcome {
        val serial = item.serialNumber.trim()
        if (serial.isBlank()) return ArshinCheckOutcome.Error("Заводской номер не указан")

        return try {
            val serialFilter = "mi.number:\"${escapeSolr(serial)}\""
            val filters = buildList {
                add(serialFilter)
                grsiNumber?.trim()?.takeIf { it.isNotBlank() }?.let {
                    add("mit_number:\"${escapeSolr(it)}\"")
                }
                item.modelType.trim().takeIf { it.isNotBlank() }?.let {
                    add("mi.modification:\"${escapeSolr(it)}\"")
                }
            }
            val filterAttempts = if (filters.size > 1) listOf(filters, listOf(serialFilter)) else listOf(filters)
            var docs: List<ArshinVriDoc> = emptyList()

            for (attempt in filterAttempts) {
                val response = api.searchVerificationRecords(
                    filterQueries = attempt,
                    query = "*:*",
                    rows = 100
                )
                if (!response.isSuccessful) {
                    if (attempt == filterAttempts.last()) {
                        return ArshinCheckOutcome.Error("Ошибка сервиса Аршин: HTTP ${response.code()}")
                    }
                    continue
                }

                docs = response.body()?.response?.docs
                    .orEmpty()
                    .filter { it.serialNumber?.trim() == serial }
                    .distinctBy { it.vriId }
                if (docs.isNotEmpty()) break
            }
            docs = preferRecognizedModel(docs, item.modelType)
                .sortedByDescending { parseDate(it.verificationDateRaw) ?: 0L }

            if (docs.isEmpty()) {
                dao.updateSyncStatus(
                    itemId = item.id,
                    status = ArshinSyncStatus.NOT_FOUND,
                    verdict = VerificationVerdict.EXPIRED,
                    updatedAt = System.currentTimeMillis()
                )
                ArshinCheckOutcome.NotFound
            } else {
                val distinctModels = docs.map { "${it.mitNumber.orEmpty()}|${it.mitNotation.orEmpty()}" }.distinct()
                if (distinctModels.size > 1) {
                    ArshinCheckOutcome.FoundMultiple(docs)
                } else {
                    saveHistory(item, docs)
                }
            }
        } catch (e: Exception) {
            dao.updateSyncStatus(
                itemId = item.id,
                status = ArshinSyncStatus.PENDING_SYNC,
                verdict = VerificationVerdict.UNKNOWN,
                updatedAt = System.currentTimeMillis()
            )
            ArshinCheckOutcome.Error(e.localizedMessage ?: e.javaClass.simpleName)
        }
    }

    suspend fun verifyByVriIdAndSave(
        item: InspectionItemEntity,
        vriId: String
    ): ArshinCheckOutcome {
        val cleanId = vriId.trim()
        if (cleanId.isBlank()) return ArshinCheckOutcome.Error("VRI ID не указан")

        return try {
            val response = api.searchVerificationRecords(
                filterQueries = listOf("vri_id:\"${escapeSolr(cleanId)}\""),
                query = "*:*",
                rows = 20
            )

            if (!response.isSuccessful) {
                return ArshinCheckOutcome.Error("Ошибка сервиса Аршин: HTTP ${response.code()}")
            }

            val docs = response.body()?.response?.docs
                .orEmpty()
                .filter { it.vriId == cleanId }
                .distinctBy { it.vriId }
                .sortedByDescending { parseDate(it.verificationDateRaw) ?: 0L }

            if (docs.isEmpty()) {
                dao.updateSyncStatus(item.id, ArshinSyncStatus.NOT_FOUND, VerificationVerdict.EXPIRED, System.currentTimeMillis())
                ArshinCheckOutcome.NotFound
            } else {
                saveHistory(item, docs)
            }
        } catch (e: Exception) {
            dao.updateSyncStatus(item.id, ArshinSyncStatus.PENDING_SYNC, VerificationVerdict.UNKNOWN, System.currentTimeMillis())
            ArshinCheckOutcome.Error(e.localizedMessage ?: e.javaClass.simpleName)
        }
    }

    private suspend fun saveHistory(
        item: InspectionItemEntity,
        docs: List<ArshinVriDoc>
    ): ArshinCheckOutcome {
        val latest = docs.firstOrNull() ?: return ArshinCheckOutcome.NotFound
        val verificationMillis = parseDate(latest.verificationDateRaw) ?: 0L
        val validUntilMillis = parseDate(latest.validDateRaw)

        val arshinStampCode = latest.resultDocNum?.let { docNum ->
            Regex("""^[СCИI]-([А-ЯA-Z0-9]{2,4})/""", RegexOption.IGNORE_CASE)
                .find(docNum)?.groupValues?.getOrNull(1)?.uppercase(Locale("ru"))
        }

        val stampMatches = item.ocrStampCode
            ?.trim()
            ?.takeIf { it.isNotEmpty() && arshinStampCode != null }
            ?.let { ocr -> ocr.equals(arshinStampCode, ignoreCase = true) }

        val result = ArshinResultEntity(
            inspectionId = item.id,
            vriId = latest.vriId,
            regNumber = latest.mitNumber,
            orgTitle = latest.orgTitle?.trim().orEmpty().ifBlank { "Не указано" },
            arshinStampCode = arshinStampCode,
            verificationDate = verificationMillis,
            validUntilDate = validUntilMillis,
            isApplicable = latest.applicability == true,
            stampMatchesOcr = stampMatches
        )

        val verdict = when {
            !result.isApplicable -> VerificationVerdict.EXPIRED
            validUntilMillis != null && validUntilMillis < System.currentTimeMillis() -> VerificationVerdict.EXPIRED
            stampMatches == false -> VerificationVerdict.WARNING
            else -> VerificationVerdict.VALID
        }

        dao.saveArshinResultAndUpdateItem(
            itemId = item.id,
            result = result,
            syncStatus = ArshinSyncStatus.SYNCED,
            verdict = verdict
        )

        val history = docs.sortedByDescending { parseDate(it.verificationDateRaw) ?: 0L }
        return ArshinCheckOutcome.FoundHistory(result, verdict, history)
    }

    private fun escapeSolr(value: String): String =
        value.replace("\\", "\\\\")
            .replace("+", "\\+")
            .replace("-", "\\-")
            .replace("&", "\\&")
            .replace("|", "\\|")
            .replace("!", "\\!")
            .replace("(", "\\(")
            .replace(")", "\\)")
            .replace("{", "\\{")
            .replace("}", "\\}")
            .replace("[", "\\[")
            .replace("]", "\\]")
            .replace("^", "\\^")
            .replace("\"", "\\\"")
            .replace("~", "\\~")
            .replace("*", "\\*")
            .replace("?", "\\?")
            .replace(":", "\\:")

    private fun preferRecognizedModel(
        docs: List<ArshinVriDoc>,
        recognizedModel: String
    ): List<ArshinVriDoc> {
        val model = normalizeModelForMatch(recognizedModel)
        if (model.length < 3) return docs

        val matching = docs.filter { doc ->
            val arshinModel = normalizeModelForMatch(
                listOfNotNull(doc.mitNotation, doc.mitTitle).joinToString(" ")
            )
            arshinModel.contains(model)
        }
        return matching.ifEmpty { docs }
    }

    private fun normalizeModelForMatch(value: String): String =
        value.uppercase(Locale("ru")).filter(Char::isLetterOrDigit)

    private fun parseDate(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val value = raw.take(10)
        val formats = listOf(
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") },
            SimpleDateFormat("dd.MM.yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        )
        return formats.firstNotNullOfOrNull { formatter ->
            try {
                formatter.isLenient = false
                formatter.parse(value)?.time
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun formatRussianDate(raw: String): String = raw.split("-").reversed().joinToString(".")

    private fun yearFromMillis(millis: Long): Int {
        val calendar = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        calendar.timeInMillis = millis
        return calendar.get(java.util.Calendar.YEAR)
    }
}
