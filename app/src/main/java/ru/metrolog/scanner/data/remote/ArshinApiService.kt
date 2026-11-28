package ru.metrolog.scanner.data.remote
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import ru.metrolog.scanner.data.remote.dto.ArshinVriResponse
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

interface ArshinApiService {
    @GET("fundmetrology/cm/xcdb/vri/select")
    suspend fun searchVerificationRecords(
        @Query("fq") filterQueries: List<String>,
        @Query("q") query: String = "*:*",
        @Query("fl") fields: String = "vri_id,org_title,mit_number,mit_title,mit_notation,mi.mitnumber,mi.mitlevel,mi.mittype,mi.modification,mi.number,verification_date,valid_date,applicability,result_docnum,sticker_num",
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
                .connectTimeout(20, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder()
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                        .header("Accept", "application/json, text/plain, */*")
                        .header("Referer", "https://fgis.gost.ru/fundmetrology/cm/results/")
                        .build())
                }.build()
            return Retrofit.Builder().baseUrl("https://fgis.gost.ru/").client(client)
                .addConverterFactory(GsonConverterFactory.create()).build().create(ArshinApiService::class.java)
        }
    }
}
