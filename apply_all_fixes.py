import os

# 1. Фикс фильтра ФГИС Аршин (если файл fix_arshin_filter.py ещё лежит в корне — запустим его)
if os.path.exists("fix_arshin_filter.py"):
    exec(open("fix_arshin_filter.py", encoding="utf-8").read())
    os.remove("fix_arshin_filter.py")

# 2. Обновляем DeviceLicenseManager.kt: добавляем автоподгрузку ключа из GitHub Gist
lic_path = "app/src/main/java/ru/metrolog/scanner/security/DeviceLicenseManager.kt"
lic_src = open(lic_path, "r", encoding="utf-8").read()

if "syncGeminiKeyFromRemote" not in lic_src:
    gist_url = "https://gist.githubusercontent.com/Olegvictorov-bot/20ac40107e4e6b7c30f90a357c22a795/raw/"
    sync_method = f'''
    fun syncGeminiKeyFromRemote() {{
        Thread {{
            try {{
                val conn = java.net.URL("{gist_url}").openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Cache-Control", "no-cache")
                if (conn.responseCode == 200) {{
                    val raw = conn.inputStream.bufferedReader().readText().trim()
                    val extracted = if (raw.startsWith("{{")) {{
                        org.json.JSONObject(raw).optString("gemini_api_key", "").trim()
                    }} else {{
                        raw.lineSequence().map {{ it.trim().trim('"') }}.firstOrNull {{ it.startsWith("AIza") || it.startsWith("AQ.") }} ?: ""
                    }}
                    if (extracted.isNotBlank()) {{
                        saveGeminiApiKey(extracted)
                    }}
                }}
                conn.disconnect()
            }} catch (_: Exception) {{}}
        }}.start()
    }}
'''
    target = "    fun getGeminiApiKey(): String ="
    assert target in lic_src, "Target not found in DeviceLicenseManager.kt"
    lic_src = lic_src.replace(target, sync_method + "\n" + target, 1)
    open(lic_path, "w", encoding="utf-8").write(lic_src)
    print("GIST_SYNC_ADDED")

# 3. Вызываем lm.syncGeminiKeyFromRemote() в MainActivity.kt при запуске
act_path = "app/src/main/java/ru/metrolog/scanner/MainActivity.kt"
act_src = open(act_path, "r", encoding="utf-8").read()
if "syncGeminiKeyFromRemote" not in act_src:
    act_src = act_src.replace("val lm = DeviceLicenseManager(ctx)", "val lm = DeviceLicenseManager(ctx); lm.syncGeminiKeyFromRemote()", 1)
    open(act_path, "w", encoding="utf-8").write(act_src)
    print("MAIN_ACTIVITY_UPDATED")

# 4. Обновляем InstrumentClassifier.kt для универсальной работы с ключами AQ. и AIza
cls_path = "app/src/main/java/ru/metrolog/scanner/domain/ocr/InstrumentClassifier.kt"
cls_src = open(cls_path, "r", encoding="utf-8").read()
old_url_block = '''                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()'''

new_url_block = '''                val cleanKey = apiKey.trim()
                val reqBuilder = Request.Builder().post(body.toRequestBody("application/json".toMediaType()))
                if (cleanKey.startsWith("AQ.")) {
                    reqBuilder
                        .url("https://aiplatform.googleapis.com/v1/publishers/google/models/$model:generateContent?key=$cleanKey")
                        .header("x-goog-api-key", cleanKey)
                } else {
                    reqBuilder.url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$cleanKey")
                }
                val req = reqBuilder.build()'''

if old_url_block in cls_src:
    cls_src = cls_src.replace(old_url_block, new_url_block, 1)
    open(cls_path, "w", encoding="utf-8").write(cls_src)
    print("CLASSIFIER_UPDATED")
