package com.shiyam.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GeminiClient(private val apiKey: String) {

    fun ask(question: String): String {
        if (apiKey.isBlank()) {
            return "AI is not configured yet. Add your Gemini API key as JARVIS_GEMINI_API_KEY, then rebuild."
        }
        var connection: HttpURLConnection? = null
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            val body = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT)))
                )
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", question)))
                    )
                )
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("maxOutputTokens", 512)
                        .put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                )
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) return errorMessage(code)

            val parts = JSONObject(raw)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
            val text = buildString {
                if (parts != null) for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text", "").orEmpty())
            }.trim()
            if (text.isEmpty()) "I couldn't generate a response to that. Please try rephrasing." else text
        } catch (e: Exception) {
            "I couldn't reach the AI service. Please check your internet connection."
        } finally {
            connection?.disconnect()
        }
    }

    private fun errorMessage(code: Int): String = when (code) {
        400, 401, 403 -> "The AI service rejected my API key. Please check the Gemini key and rebuild."
        429 -> "The AI service is rate limited right now. Please try again in a minute."
        in 500..599 -> "The AI service is having trouble. Please try again shortly."
        else -> "The AI service returned error $code."
    }

    private companion object {
        const val MODEL = "gemini-2.5-flash"
        const val SYSTEM_PROMPT =
            "You are JARVIS, a concise voice assistant on an Android phone. Your answers are read aloud, " +
                "so reply in plain spoken English, at most three short sentences, with no markdown, " +
                "bullet points, emojis or URLs."
    }
}
