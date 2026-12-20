package com.omkaragroups.gvleads

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Sends one prompt to Gemini and returns the answer text. The agents ask for JSON in the prompt. */
object Gemini {
    private val MODELS = listOf("gemini-flash-latest", "gemini-2.5-flash", "gemini-flash-lite-latest", "gemini-2.5-flash-lite")

    fun ask(key: String, prompt: String): String {
        if (key.isBlank()) throw Exception("Gemini key పెట్టండి.")
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.6))
            .toString()
        var last = "AI జవాబు ఇవ్వలేదు. ఇంటర్నెట్ చూసి మళ్లీ ప్రయత్నించండి."
        for (m in MODELS) {
            val (code, text) = post("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent", key, body)
            when {
                code in 200..299 -> {
                    val parts = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts") ?: throw Exception("AI జవాబు ఖాళీగా వచ్చింది.")
                    val sb = StringBuilder()
                    for (i in 0 until parts.length()) sb.append(parts.optJSONObject(i)?.optString("text") ?: "")
                    return sb.toString()
                }
                code == 400 && text.contains("API_KEY", true) -> throw Exception("Gemini key సరిగా లేదు.")
                code == 401 || code == 403 -> throw Exception("Gemini key సరిగా లేదు ($code).")
                code == 0 || code == 404 || code == 429 || code >= 500 -> { last = "AI బిజీగా ఉంది ($code). ఒక నిమిషం తర్వాత ప్రయత్నించండి."; continue }
                else -> throw Exception("AI error $code")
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
            throw Exception("ఇంటర్నెట్ లేదు.")
        } catch (e: java.net.SocketTimeoutException) {
            0 to "timeout"
        } finally { c.disconnect() }
    }
}
