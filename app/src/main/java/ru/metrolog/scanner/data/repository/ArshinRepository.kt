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
            val cleanedModel = clean.replace(Regex("^(мод\\.?|модификация|тип)\\s+", RegexOption.IGNORE_CASE), "").trim()
            val filterExpr = if (isGrsiNumber) "mi.number:" + q + clean + q else "mi.mitnotation:" + q + cleanedModel + q
            val enc = URLEncoder.encode(filterExpr, "UTF-8")
            val url = "https://fgis.gost.ru/fundmetrology/api/registry/4/data?pageNumber=1&pageSize=30&orgID=CURRENT_ORG&filter=" + enc
            val request = okhttp3.Request.Builder().url(url).get().build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return@runCatching emptyList()
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return@runCatching emptyList()
            parseGrsiRegistryResponse(body)
        }.getOrElse { emptyList() }
    }
}
