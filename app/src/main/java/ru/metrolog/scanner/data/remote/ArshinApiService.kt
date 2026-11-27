package ru.metrolog.scanner.data.remote
import okhttp3.*
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import ru.metrolog.scanner.data.remote.dto.ArshinVriResponse
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

interface ArshinApiService {
    @GET("fundmetrology/cm/xcdb/vri/select")
    suspend fun searchVerificationRecords(
        @Query("fq") filterQueries: List<String>,
        @Query("q") query: String = "*:*",
        @Query("fl") fields: String = "vri_id,org_title,mit_number,mit_title,mit_notation,mi.number,verification_date,valid_date,applicability,result_docnum,sticker_num,sign_pass,sign_mi",
        @Query("sort") sort: String = "verification_date desc",
        @Query("rows") rows: Int = 20,
        @Query("wt") format: String = "json"
    ): Response<ArshinVriResponse>

    companion object {
        fun create(isDebug: Boolean = false): ArshinApiService {
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
                override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            })
            val ssl = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
            val client = OkHttpClient.Builder()
                .sslSocketFactory(ssl.socketFactory, trustAll[0] as X509TrustManager)
                .hostnameVerifier { _, _ -> true }
                .connectTimeout(20, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder()
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                        .header("Accept", "application/json, text/plain, */*")
                        .header("Accept-Language", "ru-RU,ru;q=0.9")
                        .header("Referer", "https://fgis.gost.ru/fundmetrology/cm/results/")
                        .header("Origin", "https://fgis.gost.ru")
                        .build())
                }
                .addInterceptor(RetryInterceptor(2))
                .apply { if (isDebug) addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BODY }) }
                .build()
            return Retrofit.Builder().baseUrl("https://fgis.gost.ru/").client(client)
                .addConverterFactory(GsonConverterFactory.create()).build().create(ArshinApiService::class.java)
        }
    }
}

class RetryInterceptor(private val maxRetries: Int) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
        var attempt = 0; var lastEx: IOException? = null
        while (attempt < maxRetries) {
            try {
                val res = chain.proceed(chain.request())
                if (res.isSuccessful || res.code in 400..499) return res
                val code = res.code; res.close()
                lastEx = IOException("HTTP $code")
            } catch (e: IOException) { lastEx = e }
            attempt++; if (attempt < maxRetries) Thread.sleep(800L * attempt)
        }
        throw lastEx ?: IOException("ФГИС «Аршин» недоступен")
    }
}
