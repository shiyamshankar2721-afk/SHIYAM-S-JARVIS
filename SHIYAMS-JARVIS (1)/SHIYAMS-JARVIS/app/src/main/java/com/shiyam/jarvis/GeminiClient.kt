package com.shiyam.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GeminiClient(private val apiKey: String) {

    private class Failure(val code: Int, val retryWithNextModel: Boolean, val kind: String = "")

    fun ask(question: String): String {
        if (apiKey.isBlank()) {
            return "AI is not configured yet. Add your Gemini API key as JARVIS_GEMINI_API_KEY, then rebuild."
        }
        var last: Failure? = null
        for (model in MODELS) {
            try {
                val result = request(model, question)
                if (result is String) return result
                last = result as Failure
                if (!last.retryWithNextModel) break
            } catch (e: java.net.UnknownHostException) {
                last = Failure(0, false, "offline")
                break
            } catch (e: java.net.SocketTimeoutException) {
                last = Failure(0, true, "timeout")
            } catch (e: java.io.IOException) {
                last = Failure(0, true, "network")
            } catch (e: Exception) {
                last = Failure(0, true, "error: ${e.javaClass.simpleName}")
            }
        }
        return errorMessage(last?.code ?: 0, last?.kind.orEmpty())
    }

    /** Returns the answer text (String) or a Failure. */
    private fun request(model: String, question: String): Any {
        var connection: HttpURLConnection? = null
        try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 40000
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
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                // 404 = model not available to this key, 429 = quota on this model: try the next one.
                return Failure(code, code == 404 || code == 429)
            }
            val parts = JSONObject(raw)
                .optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
            val text = buildString {
                if (parts != null) for (i in 0 until parts.length()) {
                    append(parts.optJSONObject(i)?.optString("text", "").orEmpty())
                }
            }.trim()
            return if (text.isEmpty()) "I couldn't generate a response to that. Please try rephrasing." else text
        } finally {
            connection?.disconnect()
        }
    }

    private fun errorMessage(code: Int, kind: String): String = when {
        kind == "offline" -> "I can't reach the internet right now. Please check your connection."
        kind == "timeout" -> "The AI took too long to answer. Please try again."
        kind == "network" -> "I lost the connection to the AI service. Please try again."
        kind.startsWith("error") -> "I hit a problem talking to the AI. $kind."
        else -> httpMessage(code)
    }

    private fun httpMessage(code: Int): String = when (code) {
        400, 401, 403 -> "The AI service rejected my API key. Please check the Gemini key and rebuild."
        404 -> "The AI model is not available for this key. Error 404."
        429 -> "The AI service is rate limited right now. Please try again in a minute."
        in 500..599 -> "The AI service is having trouble. Please try again shortly."
        else -> "The AI service returned error $code."
    }

    private companion object {
        // Tried in order (fastest first); the first one that works is used.
        val MODELS = listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-2.5-flash")
        const val SYSTEM_PROMPT =
            "You are JARVIS, a concise voice assistant on an Android phone. Your answers are read aloud, " +
                "so reply in plain spoken English, at most three short sentences, with no markdown, " +
                "bullet points, emojis or URLs."
    }
}
