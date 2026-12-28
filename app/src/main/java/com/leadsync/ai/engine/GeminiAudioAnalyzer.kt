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
    @SerializedName("next_action") val nextAction: String = ""
)

object GeminiAudioAnalyzer {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()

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
            You are an expert Indian sales telecalling assistant for FD Credit Card & financial leads.
            Listen carefully to this phone call recording (Hindi, Hinglish, Marathi, or English).
            Customer Name: $leadName
            Product: ${productName.ifBlank { "ZET FD Credit Card" }}

            Return ONLY valid JSON with these exact keys:
            {
              "sentiment": "POSITIVE" or "NEGATIVE" or "NEUTRAL" or "CALLBACK",
              "follow_up_required": true or false,
              "follow_up_date": "Exact day/time mentioned by customer for callback, else empty string",
              "summary": "2-3 concise lines in simple Hindi/Hinglish summarizing what was discussed (including FD payment/KYC/WhatsApp detail request)",
              "next_action": "Short actionable next step in Hindi/Hinglish (e.g., 'WhatsApp par details bhejein', 'Shaam 5 baje FD retry ke liye call karein')"
            }

            Rules:
            - POSITIVE: Customer is interested, agreed to make FD / complete KYC / requested details on WhatsApp.
            - NEGATIVE: Customer clearly refused, not interested, wrong number, or asked not to call.
            - CALLBACK: Customer was busy, asked to call back later, or call disconnected early.
            - NEUTRAL: General inquiry or unclear outcome.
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
                "temperature" to 0.2,
                "responseMimeType" to "application/json"
            )
        )

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val body = gson.toJson(payloadMap).toRequestBody("application/json; charset=utf-8".toMediaType())

        val request = Request.Builder().url(url).post(body).build()
        client.newCall(request).execute().use { response ->
            val responseText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Gemini API Error (${response.code}): ${responseText.take(250)}")
            }
            val root = JsonParser.parseString(responseText).asJsonObject
            val candidateText = root.getAsJsonArray("candidates")
                ?.get(0)?.asJsonObject
                ?.getAsJsonObject("content")
                ?.getAsJsonArray("parts")
                ?.get(0)?.asJsonObject
                ?.get("text")?.asString
                ?: throw IllegalStateException("Empty Gemini response")

            val cleanedJson = candidateText
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()

            return gson.fromJson(cleanedJson, GeminiAnalysisResult::class.java)
        }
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
