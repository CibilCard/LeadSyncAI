package com.leadsync.ai.engine

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class GeminiAnalysisResult(
    @SerializedName("sentiment") val sentiment: String = "NEUTRAL",
    @SerializedName("follow_up_required") val followUpRequired: Boolean = false,
    @SerializedName("follow_up_date") val followUpDate: String = "",
    @SerializedName("summary") val summary: String = "",
    @SerializedName("next_action") val nextAction: String = "",
    @SerializedName("customer_objection") val customerObjection: String = "",
    @SerializedName("suggested_whatsapp_reply") val suggestedWhatsAppReply: String = ""
)

object GeminiAudioAnalyzer {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private val fallbackModels = listOf("gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash")

    fun testApiConnection(apiKey: String, preferredModel: String): Pair<Boolean, String> {
        if (apiKey.isBlank()) return false to "Please enter your Gemini API Key first."
        val modelsToTry = (listOf(preferredModel) + fallbackModels).distinct()
        var lastError = ""
        for (m in modelsToTry) {
            val payload = mapOf(
                "contents" to listOf(mapOf("parts" to listOf(mapOf("text" to "Reply with OK"))))
            )
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent?key=$apiKey"
            val req = Request.Builder()
                .url(url)
                .post(gson.toJson(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        return true to "Connected! Working model: $m"
                    }
                    lastError = "($m -> HTTP ${resp.code}): ${txt.take(180)}"
                    if (resp.code == 401 || resp.code == 403) {
                        return false to "Invalid API Key $lastError"
                    }
                }
            } catch (e: Exception) {
                return false to "Network Error: ${e.message}"
            }
        }
        return false to "All models failed. Last error: $lastError"
    }

    fun analyzeRecording(
        context: Context,
        audioUri: Uri,
        fileName: String,
        leadName: String,
        productName: String,
        apiKey: String,
        model: String
    ): GeminiAnalysisResult {
        require(apiKey.isNotBlank()) { "Gemini API Key missing. Please set it in Settings." }

        val audioBytes = context.contentResolver.openInputStream(audioUri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Cannot read recording file: $fileName")

        if (audioBytes.size > 19 * 1024 * 1024) {
            throw IllegalStateException("Recording exceeds 19MB inline limit: $fileName")
        }

        val mimeType = detectAudioMime(fileName)
        val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)

        val prompt = """
            You are an expert Indian sales telecalling assistant.
            Listen carefully to this phone call recording (Hindi, Hinglish, Marathi, or English).
            Customer Name: $leadName
            Product: ${productName.ifBlank { "Financial Product" }}

            Return ONLY valid JSON with these exact keys:
            {
              "sentiment": "POSITIVE" or "NEGATIVE" or "NEUTRAL" or "CALLBACK",
              "follow_up_required": true or false,
              "follow_up_date": "Exact day/time mentioned by customer for callback, else empty string",
              "summary": "2-3 concise lines in simple Hindi/Hinglish summarizing what was discussed",
              "next_action": "Short actionable next step in Hindi/Hinglish",
              "customer_objection": "Main question, doubt, or objection raised by customer (for Knowledge Base training), else empty string",
              "suggested_whatsapp_reply": "Ready-to-send polite 2-3 line WhatsApp message in Hindi/Hinglish directly addressing what was discussed on this call"
            }
        """.trimIndent()

        val payloadMap = mapOf(
            "contents" to listOf(
                mapOf(
                    "parts" to listOf(
                        mapOf("text" to prompt),
                        mapOf(
                            "inline_data" to mapOf(
                                "mime_type" to mimeType,
                                "data" to base64Audio
                            )
                        )
                    )
                )
            ),
            "generationConfig" to mapOf(
                "responseMimeType" to "application/json"
            )
        )

        val jsonText = callGeminiWithFallback(gson.toJson(payloadMap), apiKey, model)
        return gson.fromJson(jsonText, GeminiAnalysisResult::class.java)
    }

    // Generates a tailored WhatsApp reply draft based on Call Summary + Customer's WhatsApp Query + Knowledge Base
    fun generateWhatsAppReplyDraft(
        leadName: String,
        productName: String,
        callSummary: String,
        csvRemark: String,
        customerQuery: String,
        knowledgeSnippets: String,
        apiKey: String,
        model: String
    ): String {
        if (apiKey.isBlank()) return ""
        val prompt = """
            You are an expert Indian sales advisor assistant.
            Write a polite, clear, trustworthy 2-4 line WhatsApp reply in simple Hindi/Hinglish for the customer.
            Customer Name: $leadName
            Product: ${productName.ifBlank { "FD Credit Card" }}
            Previous Call Summary: ${callSummary.ifBlank { "No call yet" }}
            Current Application Remark: ${csvRemark.ifBlank { "None" }}
            Customer's WhatsApp Question: $customerQuery
            Past Knowledge Base Context: ${knowledgeSnippets.ifBlank { "None" }}

            Output ONLY the ready-to-send WhatsApp message text (no quotes, no markdown, no extra explanation).
        """.trimIndent()

        val payloadMap = mapOf(
            "contents" to listOf(
                mapOf("parts" to listOf(mapOf("text" to prompt)))
            )
        )
        return callGeminiWithFallback(gson.toJson(payloadMap), apiKey, model).trim()
    }

    private fun callGeminiWithFallback(jsonBody: String, apiKey: String, model: String): String {
        val modelsToTry = (listOf(model) + fallbackModels).distinct()
        var lastError = ""

        for (candidateModel in modelsToTry) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$candidateModel:generateContent?key=$apiKey"
            val body = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder().url(url).post(body).build()

            client.newCall(request).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val root = JsonParser.parseString(responseText).asJsonObject
                    val candidateText = root.getAsJsonArray("candidates")
                        ?.get(0)?.asJsonObject
                        ?.getAsJsonObject("content")
                        ?.getAsJsonArray("parts")
                        ?.get(0)?.asJsonObject
                        ?.get("text")?.asString
                        ?: throw IllegalStateException("Empty Gemini response")

                    return candidateText
                        .removePrefix("```json")
                        .removePrefix("```")
                        .removeSuffix("```")
                        .trim()
                }
                lastError = "Gemini API Error (${response.code}) [$candidateModel]: ${responseText.take(220)}"
                if (response.code != 404) {
                    throw IllegalStateException(lastError)
                }
            }
        }
        throw IllegalStateException(lastError)
    }

    private fun detectAudioMime(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mp3"
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "amr", "3gp" -> "audio/3gpp"
            else -> "audio/mp3"
        }
    }
}
