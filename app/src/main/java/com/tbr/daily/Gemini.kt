package com.tbr.daily

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Sends a photo of a written to-do list to Gemini and returns {"works":[{title,time,minutes}]} as text. */
object Gemini {
    private val MODELS = listOf("gemini-flash-latest", "gemini-2.5-flash", "gemini-flash-lite-latest", "gemini-2.5-flash-lite")

    private const val PROMPT = """This photo shows a to-do list or a day's work plan, handwritten or printed, in Telugu, English or both mixed.
Read every work item on it, in order. For each item return:
- "title": the work, short and clear, kept in the same language and script it is written in. Fix obvious spelling only.
- "time": the start time if one is written next to it, as 24-hour "HH:MM" (read 11.30, 11:30 am, ఉదయం 11 etc.), otherwise null.
- "minutes": your realistic estimate of how many minutes this work takes for a busy business owner in India (meetings 30-60, phone calls 10-15, site visits 60-120, bank work 45, travel as needed). Use a written duration if there is one.
Ignore headings, dates and crossed-out items. Return only JSON: {"works":[{"title":"...","time":null,"minutes":30}]}"""

    fun readList(key: String, jpeg: ByteArray): String {
        if (key.isBlank()) throw Exception("Add your Gemini key in Settings first.")
        val img = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", PROMPT))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", img))))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.2))
            .toString()
        var last = "Gemini did not answer. Check the internet and try again."
        for (m in MODELS) {
            val (code, text) = post("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent", key, body)
            when {
                code in 200..299 -> {
                    val parts = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts") ?: throw Exception("No works found in the photo.")
                    val sb = StringBuilder()
                    for (i in 0 until parts.length()) sb.append(parts.optJSONObject(i)?.optString("text") ?: "")
                    val raw = sb.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                    return if (raw.startsWith("[")) JSONObject().put("works", JSONArray(raw)).toString()
                    else JSONObject(raw).toString()
                }
                code == 400 && text.contains("API_KEY", true) -> throw Exception("The Gemini key is not valid. Check it in Settings.")
                code == 401 || code == 403 -> throw Exception("The Gemini key is not valid ($code). Check it in Settings.")
                code == 0 || code == 404 || code == 429 || code >= 500 -> { last = "Gemini is busy ($code). Try again in a minute."; continue }
                else -> throw Exception("Gemini error $code: " + text.take(160))
            }
        }
        throw Exception(last)
    }

    private fun post(url: String, key: String, body: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000
            c.readTimeout = 90_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", key)
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val txt = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            code to txt
        } catch (e: java.net.UnknownHostException) {
            throw Exception("No internet. Connect and try again.")
        } catch (e: java.net.SocketTimeoutException) {
            0 to "timeout"
        } finally { c.disconnect() }
    }
}
