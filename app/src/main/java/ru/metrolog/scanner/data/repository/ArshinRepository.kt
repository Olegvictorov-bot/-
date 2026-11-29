package ru.metrolog.scanner.data.repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.data.local.entity.*
import ru.metrolog.scanner.data.remote.ArshinApiService
import ru.metrolog.scanner.data.remote.dto.ArshinVriDoc
import java.io.IOException
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

data class GrsiRegistryInfo(
    val regNumber: String,
    val title: String,
    val notation: String,
    val regYear: Int?,
    val validUntil: String?,
    val mpiText: String?,
    val mpTitle: String?,
    val otPdfUrl: String?,
    val mpPdfUrl: String?
)

sealed class ArshinCheckOutcome {
    data class FoundHistory(val latestResult: ArshinResultEntity, val verdict: VerificationVerdict, val allRecords: List<ArshinVriDoc>) : ArshinCheckOutcome()
    data class FoundMultiple(val candidates: List<ArshinVriDoc>) : ArshinCheckOutcome()
    data object NotFound : ArshinCheckOutcome()
    data class Error(val message: String) : ArshinCheckOutcome()
}

class ArshinRepository(private val api: ArshinApiService, private val dao: InspectionDao) {
    private val rawHttp: OkHttpClient by lazy {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
        OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trustAll[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    suspend fun searchGrsiByModel(modelType: String): List<GrsiRegistryInfo> = withContext(Dispatchers.IO) {
        val clean = modelType.trim()
        if (clean.length < 2) return@withContext emptyList()
        runCatching {
            val isGrsiNumber = Regex("^\\d{2,6}-\\d{2,4}$").matches(clean)
            val cleanedModel = clean.replace(Regex("^(мод\.?|модификация|тип)\s+", RegexOption.IGNORE_CASE), "").trim()
            val filterExpr = if (isGrsiNumber) {
                "mi.number:\"$clean\""
            } else {
                "mi.mitnotation:\"$cleanedModel\""
            }
            val enc = URLEncoder.encode(filterExpr, "UTF-8")
            val url = "https://fgis.gost.ru/fundmetrology/api/registry/4/data?pageNumber=1&pageSize=30&orgID=CURRENT_ORG&filter=$enc"
            val req = Request.Builder().url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
                .header("Accept", "application/json")
                .header("Referer", "https://fgis.gost.ru/fundmetrology/registry/4")
                .build()
            val resp = rawHttp.newCall(req).execute()
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful || body.isBlank()) return@withContext emptyList()
            val items = JSONObject(body).optJSONObject("result")?.optJSONArray("items") ?: return@withContext emptyList()
            val list = mutableListOf<GrsiRegistryInfo>()
            for (i in 0 until items.length()) {
                val obj = items.getJSONObject(i)
                val props = obj.optJSONObject("properties") ?: obj
                val regNum = props.optString("mi.number").ifBlank { obj.optString("number") }
                if (regNum.isBlank()) continue
                val year = regNum.substringAfter("-", "").take(2).toIntOrNull()?.let { if (it > 50) 1900 + it else 2000 + it }
                val docId = obj.optString("id").ifBlank { props.optString("id") }
                val otUrl = if (docId.isNotBlank()) "https://fgis.gost.ru/fundmetrology/api/registry/4/document/$docId/description" else null
                val mpUrl = if (docId.isNotBlank()) "https://fgis.gost.ru/fundmetrology/api/registry/4/document/$docId/method" else null
                list.add(
                    GrsiRegistryInfo(
                        regNumber = regNum,
                        title = props.optString("mi.title").ifBlank { "Средство измерений" },
                        notation = props.optString("mi.mitnotation").ifBlank { clean },
                        regYear = year,
                        validUntil = props.optString("cert.enddate").take(10).takeIf { it.isNotBlank() },
                        mpiText = props.optString("mi.verificationinterval").takeIf { it.isNotBlank() },
                        mpTitle = props.optString("mp.title").ifBlank { props.optString("mi.verificationmethod") }.takeIf { it.isNotBlank() },
                        otPdfUrl = otUrl,
                        mpPdfUrl = mpUrl
                    )
                )
            }
            list.distinctBy { it.regNumber }.sortedByDescending { it.regYear ?: 0 }
        }.getOrElse { emptyList() }
    }

    suspend fun verifyByVriIdAndSave(item: InspectionItemEntity, vriId: String): ArshinCheckOutcome {
        return try {
            val res = api.searchVerificationRecords(listOf("vri_id:\"$vriId\""))
            val doc = res.body()?.response?.docs?.firstOrNull() ?: return verifyAndSaveInstrument(item)
            val entity = mapDocToResultEntity(item.id, doc)
            val verdict = calculateVerdict(entity)
            dao.saveArshinResultAndUpdateItem(item.id, entity, ArshinSyncStatus.SYNCED, verdict)
            ArshinCheckOutcome.FoundHistory(entity, verdict, listOf(doc))
        } catch (e: Exception) { verifyAndSaveInstrument(item) }
    }

    suspend fun verifyAndSaveInstrument(item: InspectionItemEntity, selectedGrsi: String? = null): ArshinCheckOutcome {
        val rawSerial = item.serialNumber.trim()
        if (rawSerial.isBlank()) return ArshinCheckOutcome.Error("Не указан заводской номер СИ")
        val variants = buildSerialVariants(rawSerial)
        return try {
            val parts = variants.map { v -> if (v.endsWith("*")) "mi.number:$v" else "mi.number:\"${v.replace("\"", "")}\"" }
            val fq = mutableListOf("(${parts.joinToString(" OR ")})")
            if (!selectedGrsi.isNullOrBlank()) {
                fq.add("mit_number:\"${selectedGrsi.trim()}\"")
            }
            val res = api.searchVerificationRecords(fq, rows = 100)
            if (!res.isSuccessful) {
                val errBody = res.errorBody()?.string()?.take(120).orEmpty()
                throw IOException("HTTP ${res.code()} $errBody")
            }
            var docs = res.body()?.response?.docs.orEmpty()
        val rawModel = item.modelType.trim()
        val normModel = normalizeCyrillicLookalikes(rawModel)
        if (rawModel.isNotBlank() && docs.isNotEmpty()) {
            val rawTokens = rawModel.split(Regex("""[\s\-/]+""")).filter { it.length >= 2 }
            val normTokens = normModel.split(Regex("""[\s\-/]+""")).filter { it.length >= 2 }
            val filtered = docs.filter { doc ->
                val rawHay = "${doc.mitNotation.orEmpty()} ${doc.mitTitle.orEmpty()}"
                val normHay = normalizeCyrillicLookalikes(rawHay)
                rawHay.contains(rawModel, true) ||
                    normHay.contains(normModel, true) ||
                    (rawTokens.isNotEmpty() && rawTokens.all { rawHay.contains(it, true) }) ||
                    (normTokens.isNotEmpty() && normTokens.all { normHay.contains(it, true) })
            }
            if (filtered.isNotEmpty()) docs = filtered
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
                val entity = mapDocToResultEntity(item.id, latestDoc)
                val verdict = calculateVerdict(entity)
                val updatedItem = item.copy(
                    instrumentName = latestDoc.mitTitle?.takeIf { it.isNotBlank() } ?: item.instrumentName,
                    modelType = latestDoc.mitNotation?.takeIf { it.isNotBlank() } ?: item.modelType
                )
                if (updatedItem != item) {
                    dao.upsertInspectionItem(updatedItem)
                }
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
            val base = clean.substringBefore("/")
            variants.add(base)
            variants.add("$base/*")
        } else if (clean.length >= 5) {
            variants.add("$clean/*")
        }
        val stripped = clean.trimStart('0')
        if (stripped.isNotEmpty() && stripped != clean) variants.add(stripped)
        return variants.toList()
    }

    private fun calculateVerdict(r: ArshinResultEntity): VerificationVerdict {
        if (!r.isApplicable) return VerificationVerdict.EXPIRED
        val now = System.currentTimeMillis()
        if (r.validUntilDate != null && r.validUntilDate < now) return VerificationVerdict.EXPIRED
        if (r.validUntilDate != null && (r.validUntilDate - now) < 30L * 24 * 60 * 60 * 1000) return VerificationVerdict.WARNING
        return VerificationVerdict.VALID
    }

    private fun mapDocToResultEntity(id: Long, doc: ArshinVriDoc): ArshinResultEntity {
        return ArshinResultEntity(
            inspectionId = id, vriId = doc.vriId, regNumber = doc.mitNumber, orgTitle = doc.orgTitle ?: "Не указано",
            arshinStampCode = doc.resultDocNum ?: doc.stickerNum,
            verificationDate = parseIsoDate(doc.verificationDateRaw) ?: 0L,
            validUntilDate = parseIsoDate(doc.validDateRaw),
            isApplicable = doc.applicability ?: false, stampMatchesOcr = null
        )
    }

    private fun parseIsoDate(raw: String?): Long? = raw?.takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
    private fun normalizeCyrillicLookalikes(s: String): String {
        val map = mapOf('A' to 'А', 'B' to 'В', 'C' to 'С', 'E' to 'Е', 'H' to 'Н', 'K' to 'К', 'M' to 'М', 'O' to 'О', 'P' to 'Р', 'T' to 'Т', 'X' to 'Х')
        return s.uppercase(Locale("ru")).map { map[it] ?: it }.joinToString("")
    }
}
