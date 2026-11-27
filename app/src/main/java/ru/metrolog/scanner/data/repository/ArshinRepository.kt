package ru.metrolog.scanner.data.repository
import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.data.local.entity.*
import ru.metrolog.scanner.data.remote.ArshinApiService
import ru.metrolog.scanner.data.remote.dto.ArshinVriDoc
import java.io.IOException
import java.time.Instant
import java.util.Locale

sealed class ArshinCheckOutcome {
    data class FoundHistory(val latestResult: ArshinResultEntity, val verdict: VerificationVerdict, val allRecords: List<ArshinVriDoc>) : ArshinCheckOutcome()
    data class FoundMultiple(val candidates: List<ArshinVriDoc>) : ArshinCheckOutcome()
    data object NotFound : ArshinCheckOutcome()
    data class Error(val message: String) : ArshinCheckOutcome()
}

class ArshinRepository(private val api: ArshinApiService, private val dao: InspectionDao) {
    companion object {
        private val DOCNUM_STAMP_REGEX = Regex("""^[СCИI]-([А-ЯA-Z0-9]{2,4})/""", RegexOption.IGNORE_CASE)
        private const val THIRTY_DAYS_MILLIS = 30L * 24 * 60 * 60 * 1000
    }

    suspend fun verifyByVriIdAndSave(item: InspectionItemEntity, vriId: String): ArshinCheckOutcome {
        return try {
            val res = api.searchVerificationRecords(listOf("vri_id:\"$vriId\""))
            val doc = res.body()?.response?.docs?.firstOrNull() ?: return verifyAndSaveInstrument(item)
            val entity = mapDocToResultEntity(item.id, doc, item.ocrStampCode)
            val verdict = calculateVerdict(entity)
            dao.saveArshinResultAndUpdateItem(item.id, entity, ArshinSyncStatus.SYNCED, verdict)
            ArshinCheckOutcome.FoundHistory(entity, verdict, listOf(doc))
        } catch (e: Exception) { verifyAndSaveInstrument(item) }
    }

    suspend fun verifyAndSaveInstrument(item: InspectionItemEntity): ArshinCheckOutcome {
        val rawSerial = item.serialNumber.trim()
        if (rawSerial.isBlank()) return ArshinCheckOutcome.Error("Не указан заводской номер СИ")
        val variants = buildSerialVariants(rawSerial)
        return try {
            val serialQuery = variants.joinToString(" OR ") { "\"${it.replace("\"", "")}\"" }
            val res = api.searchVerificationRecords(listOf("mi.number:($serialQuery)"), rows = 100)
            if (!res.isSuccessful) {
                val errBody = res.errorBody()?.string()?.take(120).orEmpty()
                throw IOException("HTTP ${res.code()} $errBody")
            }
            var docs = res.body()?.response?.docs.orEmpty()
            val normModel = normalizeCyrillicLookalikes(item.modelType.trim())
            if (normModel.isNotBlank() && docs.isNotEmpty()) {
                val tokens = normModel.split(Regex("""[\s\-/]+""")).filter { it.length >= 2 }
                docs = docs.filter { doc ->
                    val hay = normalizeCyrillicLookalikes("${doc.mitNotation.orEmpty()} ${doc.mitTitle.orEmpty()}")
                    hay.contains(normModel, true) || (tokens.isNotEmpty() && tokens.all { hay.contains(it, true) })
                }
            }
            if (docs.isEmpty()) {
                dao.updateSyncStatus(item.id, ArshinSyncStatus.NOT_FOUND, VerificationVerdict.EXPIRED)
                return ArshinCheckOutcome.NotFound
            }
            val sortedHistory = docs.sortedByDescending { it.verificationDateRaw.orEmpty() }
            val distinctModels = sortedHistory.map { "${it.mitNotation.orEmpty()}_${it.serialNumber.orEmpty()}" }.distinct()
            if (distinctModels.size > 1) {
                ArshinCheckOutcome.FoundMultiple(sortedHistory)
            } else {
                val latestDoc = sortedHistory.first()
                val entity = mapDocToResultEntity(item.id, latestDoc, item.ocrStampCode)
                val verdict = calculateVerdict(entity)
                dao.saveArshinResultAndUpdateItem(item.id, entity, ArshinSyncStatus.SYNCED, verdict)
                ArshinCheckOutcome.FoundHistory(entity, verdict, sortedHistory)
            }
        } catch (e: Exception) {
            dao.updateSyncStatus(item.id, ArshinSyncStatus.PENDING_SYNC, item.verdict)
            ArshinCheckOutcome.Error(e.localizedMessage ?: "Ошибка связи с ФГИС «Аршин»")
        }
    }

    private fun buildSerialVariants(serial: String): List<String> {
        val clean = serial.trim().uppercase(Locale.ROOT)
        val variants = linkedSetOf(clean)
        if (clean.contains("/")) {
            variants.add(clean.substringBefore("/"))
            variants.add(clean.replace("/", " "))
            variants.add(clean.replace("/", "-"))
        }
        val stripped = clean.trimStart('0')
        if (stripped.isNotEmpty() && stripped != clean) variants.add(stripped)
        if (stripped.all { it.isDigit() } && stripped.length in 4..7) {
            for (len in (stripped.length + 1)..8) variants.add(stripped.padStart(len, '0'))
        }
        return variants.toList()
    }

    private fun evaluateStampMatch(ocrStamp: String?, doc: ArshinVriDoc): Pair<String?, Boolean?> {
        val arshinStamp = doc.resultDocNum?.let { DOCNUM_STAMP_REGEX.find(it)?.groupValues?.getOrNull(1) }?.uppercase(Locale("ru"))
        val cleanOcr = ocrStamp?.trim()?.uppercase(Locale("ru"))?.takeIf { it.isNotBlank() }
        if (cleanOcr == null || arshinStamp == null) return arshinStamp to null
        return arshinStamp to (normalizeCyrillicLookalikes(cleanOcr) == normalizeCyrillicLookalikes(arshinStamp))
    }

    private fun calculateVerdict(r: ArshinResultEntity): VerificationVerdict {
        if (!r.isApplicable) return VerificationVerdict.EXPIRED
        val now = System.currentTimeMillis()
        if (r.validUntilDate != null && r.validUntilDate < now) return VerificationVerdict.EXPIRED
        if (r.stampMatchesOcr == false) return VerificationVerdict.WARNING
        if (r.validUntilDate != null && (r.validUntilDate - now) < THIRTY_DAYS_MILLIS) return VerificationVerdict.WARNING
        return VerificationVerdict.VALID
    }

    private fun mapDocToResultEntity(id: Long, doc: ArshinVriDoc, ocrStamp: String?): ArshinResultEntity {
        val (arshinStamp, matches) = evaluateStampMatch(ocrStamp, doc)
        return ArshinResultEntity(
            inspectionId = id, vriId = doc.vriId, regNumber = doc.mitNumber, orgTitle = doc.orgTitle ?: "Не указано",
            arshinStampCode = arshinStamp ?: doc.stickerNum,
            verificationDate = parseIsoDate(doc.verificationDateRaw) ?: 0L,
            validUntilDate = parseIsoDate(doc.validDateRaw),
            isApplicable = doc.applicability ?: false, stampMatchesOcr = matches
        )
    }

    private fun parseIsoDate(raw: String?): Long? = raw?.takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    private fun normalizeCyrillicLookalikes(s: String): String {
        val map = mapOf('A' to 'А', 'B' to 'В', 'C' to 'С', 'E' to 'Е', 'H' to 'Н', 'K' to 'К', 'M' to 'М', 'O' to 'О', 'P' to 'Р', 'T' to 'Т', 'X' to 'Х')
        return s.uppercase(Locale("ru")).map { map[it] ?: it }.joinToString("")
    }
}
