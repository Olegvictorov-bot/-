package ru.metrolog.scanner.security
import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import androidx.security.crypto.*
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
enum class UserRole(val codeChar: Char, val title: String, val description: String) {
    VIEWER('1', "Наблюдатель (Уровень 1)", "Проверка СИ по фото в ФГИС «Аршин» без выгрузки PDF-отчетов"),
    ENGINEER('2', "Инженер-метролог (Уровень 2)", "Полный доступ: серийная съемка, сверка клейм, PDF-акты, офлайн-очередь"),
    ADMIN('3', "Администратор (Уровень 3)", "Полный доступ + выдача ключей доступа и ролей сотрудникам");
    companion object { fun fromChar(c: Char): UserRole? = entries.firstOrNull { it.codeChar == c } }
}
class DeviceLicenseManager(private val context: Context) {
    companion object { private const val SALT = "M3tr0l0g_Pr0_S3cr3t_K3y_2026!#99"; private const val PREFS = "secure_license_prefs" }
    private val prefs by lazy { val mk = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(); EncryptedSharedPreferences.create(context, PREFS, mk, EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM) }
    @SuppressLint("HardwareIds")
    fun getShortDeviceId(): String { val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "FALLBACK_ID"; val hex = MessageDigest.getInstance("SHA-256").digest("$raw:$SALT".toByteArray()).take(4).joinToString("") { "%02X".format(it) }; return "${hex.substring(0, 4)}-${hex.substring(4, 8)}" }
    fun generateCodeForDeviceAndRole(deviceId: String, role: UserRole): String { val clean = deviceId.trim().uppercase().replace("-", ""); val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(SALT.toByteArray(), "HmacSHA256")) }; val raw = mac.doFinal("${role.codeChar}:$clean".toByteArray()); val alpha = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"; val sig = String(CharArray(8) { alpha[(raw[it].toInt() and 0xFF) % alpha.length] }); return "${role.codeChar}-${sig.substring(0, 4)}-${sig.substring(4, 8)}" }
    fun activateWithCode(input: String): UserRole? { val norm = input.trim().uppercase().replace("-", "").replace(" ", ""); if (norm.length != 9) return null; val role = UserRole.fromChar(norm[0]) ?: return null; val devId = getShortDeviceId(); val exp = generateCodeForDeviceAndRole(devId, role).replace("-", ""); if (MessageDigest.isEqual(exp.toByteArray(), norm.toByteArray())) { prefs.edit().putString("code", exp).putString("dev", devId).putString("role", role.name).apply(); return role }; return null }
    fun saveGeminiApiKey(k: String) = prefs.edit().putString("gemini_key", k.trim()).apply()

    fun syncGeminiKeyFromRemote() {
        Thread {
            try {
                val conn = java.net.URL("https://gist.githubusercontent.com/Olegvictorov-bot/20ac40107e4e6b7c30f90a357c22a795/raw/").openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Cache-Control", "no-cache")
                if (conn.responseCode == 200) {
                    val raw = conn.inputStream.bufferedReader().readText().trim()
                    val extracted = if (raw.startsWith("{")) {
                        org.json.JSONObject(raw).optString("gemini_api_key", "").trim()
                    } else {
                        raw.lineSequence().map { it.trim().trim('"') }.firstOrNull { it.startsWith("AIza") || it.startsWith("AQ.") } ?: ""
                    }
                    if (extracted.isNotBlank()) saveGeminiApiKey(extracted)
                }
                conn.disconnect()
            } catch (_: Exception) {}
        }.start()
    }

    fun getGeminiApiKey(): String = prefs.getString("gemini_key", "AQ.Ab8RN6IwFmBEPXyoKdjo__i4ixFP2_CQvj5iT5tzrfM1r4_5Ew")?.ifBlank { "AQ.Ab8RN6IwFmBEPXyoKdjo__i4ixFP2_CQvj5iT5tzrfM1r4_5Ew" } ?: "AQ.Ab8RN6IwFmBEPXyoKdjo__i4ixFP2_CQvj5iT5tzrfM1r4_5Ew"
    fun getCurrentRole(): UserRole? { val code = prefs.getString("code", null) ?: return null; val dev = prefs.getString("dev", null) ?: return null; val rName = prefs.getString("role", null) ?: return null; val curId = getShortDeviceId(); if (dev != curId) return null; val role = runCatching { UserRole.valueOf(rName) }.getOrNull() ?: return null; return if (code == generateCodeForDeviceAndRole(curId, role).replace("-", "")) role else null }
}
