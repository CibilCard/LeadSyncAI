package com.leadsync.ai.engine

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.leadsync.ai.data.AppDatabase
import com.leadsync.ai.data.AppPrefs
import com.leadsync.ai.data.LeadEntity
import com.leadsync.ai.data.KnowledgeEntryEntity
import com.leadsync.ai.data.ProcessedRecordingEntity
import kotlinx.coroutines.delay

object XiaomiRecordingScanner {

    data class ScanReport(
        val scannedFiles: Int,
        val matchedNewCalls: Int,
        val analyzedSuccessfully: Int,
        val errors: List<String>
    )

    private val audioExtensions = setOf("mp3", "m4a", "aac", "amr", "wav", "ogg", "3gp")

    suspend fun scanAndAnalyze(
        context: Context,
        onStatus: (String) -> Unit = {}
    ): ScanReport {
        val prefs = AppPrefs(context)
        val folderUriStr = prefs.recordingFolderUri
        if (folderUriStr.isBlank()) {
            return ScanReport(0, 0, 0, listOf("Recording folder not selected. Pick MIUI/sound_recorder/call_rec in Settings."))
        }
        if (prefs.geminiApiKey.isBlank()) {
            return ScanReport(0, 0, 0, listOf("Gemini API Key missing. Add it in Settings."))
        }

        val db = AppDatabase.getInstance(context)
        val dao = db.leadDao()
        val allLeads = dao.getAllLeads()
        if (allLeads.isEmpty()) {
            return ScanReport(0, 0, 0, listOf("No leads in database yet. Upload your daily Excel/CSV first."))
        }

        val leadsByPhone = allLeads.associateBy { it.phoneKey }
        val rootDir = DocumentFile.fromTreeUri(context, Uri.parse(folderUriStr))
            ?: return ScanReport(0, 0, 0, listOf("Cannot access selected recording folder. Re-select it in Settings."))

        val files = rootDir.listFiles()
            .filter { it.isFile && isAudioFile(it.name.orEmpty()) }
            .sortedByDescending { it.lastModified() }

        var matchedNew = 0
        var analyzed = 0
        val errors = mutableListOf<String>()
        val maxPerBatch = 15

        for (doc in files) {
            if (analyzed >= maxPerBatch) break
            val name = doc.name.orEmpty()
            val fileKey = "$name|${doc.length()}"
            if (dao.isRecordingProcessed(fileKey)) continue

            val matchedLead = matchLeadFromFilename(name, leadsByPhone, allLeads, prefs.contactPrefix)
                ?: continue

            matchedNew++
            onStatus("Analyzing (${analyzed + 1}/$maxPerBatch): ${matchedLead.customerName}...")

            try {
                val analysis = GeminiAudioAnalyzer.analyzeRecording(
                    context = context,
                    audioUri = doc.uri,
                    fileName = name,
                    leadName = matchedLead.customerName,
                    productName = matchedLead.productName,
                    apiKey = prefs.geminiApiKey,
                    model = prefs.geminiModel
                )

                val sentiment = analysis.sentiment.uppercase()
                dao.updateCallAnalysis(
                    phoneKey = matchedLead.phoneKey,
                    sentiment = sentiment,
                    followUpRequired = analysis.followUpRequired,
                    followUpDate = analysis.followUpDate,
                    summary = analysis.summary,
                    nextAction = analysis.nextAction,
                    suggestedReply = analysis.suggestedWhatsAppReply,
                    fileName = name,
                    callTs = doc.lastModified()
                )
                if (analysis.customerObjection.isNotBlank() || analysis.suggestedWhatsAppReply.isNotBlank()) {
                    dao.insertKnowledgeEntry(
                        KnowledgeEntryEntity(
                            phoneKey = matchedLead.phoneKey,
                            customerQuestionOrObjection = analysis.customerObjection.ifBlank { "General Call Inquiry" },
                            recommendedResponse = analysis.suggestedWhatsAppReply.ifBlank { analysis.nextAction },
                            callContextSummary = analysis.summary,
                            sourceType = "CALL_ANALYSIS"
                        )
                    )
                }
                dao.markRecordingProcessed(ProcessedRecordingEntity(fileKey, matchedLead.phoneKey))
                analyzed++

                if (analysis.followUpRequired || sentiment == "POSITIVE" || sentiment == "CALLBACK") {
                    NotificationHelper.showFollowUpPopup(
                        context = context,
                        notificationId = matchedLead.phoneKey.hashCode(),
                        title = "$sentiment • ${matchedLead.formattedContactName}",
                        body = buildString {
                            if (analysis.followUpDate.isNotBlank()) append("Follow-Up: ${analysis.followUpDate} | ")
                            append(analysis.summary)
                        }
                    )
                }
                delay(1500)
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                errors.add("${matchedLead.customerName}: $msg")
                if (msg.contains("(404)") || msg.contains("(401)") || msg.contains("(403)") || msg.contains("(429)")) {
                    break
                }
            }
        }

        return ScanReport(files.size, matchedNew, analyzed, errors)
    }

    fun matchLeadFromFilename(
        fileName: String,
        leadsByPhone: Map<String, LeadEntity>,
        allLeads: List<LeadEntity>,
        prefix: String
    ): LeadEntity? {
        val digitMatches = Regex("\\d{10,13}").findAll(fileName)
        for (m in digitMatches) {
            val key = m.value.takeLast(10)
            leadsByPhone[key]?.let { return it }
        }

        val cleanFile = fileName.substringBeforeLast('.').lowercase().replace(Regex("[^a-z0-9 ]"), " ")
        val cleanPrefix = prefix.trim().lowercase()
        if (cleanPrefix.isNotEmpty() && !cleanFile.contains(cleanPrefix)) {
            return null
        }

        return allLeads.firstOrNull { lead ->
            val target1 = lead.formattedContactName.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim()
            val target2 = lead.customerName.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim()
            (target1.length >= 4 && cleanFile.contains(target1)) ||
                (cleanPrefix.isNotEmpty() && target2.length >= 4 && cleanFile.contains("$cleanPrefix $target2"))
        }
    }

    private fun isAudioFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in audioExtensions
    }
}
