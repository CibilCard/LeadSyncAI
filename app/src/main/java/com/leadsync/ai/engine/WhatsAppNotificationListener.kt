package com.leadsync.ai.engine

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.leadsync.ai.data.AppDatabase
import com.leadsync.ai.data.AppPrefs
import com.leadsync.ai.data.KnowledgeEntryEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 100% Ban-Safe WhatsApp Query Reader:
 * - Only reads standard Android notifications from WhatsApp / WhatsApp Business.
 * - Never automates clicks or sends messages automatically (zero ban risk).
 * - Matches ONLY saved leads (ignores personal/family chats).
 * - Drafts an AI reply using previous Call Summary + Knowledge Base and shows a 1-tap notification.
 */
class WhatsAppNotificationListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        val extras = sbn.notification?.extras ?: return
        val senderTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val messageText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        if (senderTitle.isBlank() || messageText.isBlank()) return
        // Ignore generic summary notifications like "3 new messages"
        if (messageText.contains("new messages", ignoreCase = true) || senderTitle.equals("WhatsApp", ignoreCase = true)) return

        scope.launch {
            try {
                val context = applicationContext
                val prefs = AppPrefs(context)
                val dao = AppDatabase.getInstance(context).leadDao()
                val allLeads = dao.getAllLeads()

                val cleanTitle = senderTitle.lowercase()
                val digitsInTitle = senderTitle.filter { it.isDigit() }.takeLast(10)

                val matchedLead = allLeads.firstOrNull { lead ->
                    (digitsInTitle.length == 10 && lead.phoneKey == digitsInTitle) ||
                        cleanTitle.contains(lead.formattedContactName.lowercase()) ||
                        (prefs.contactPrefix.isNotBlank() &&
                            cleanTitle.startsWith(prefs.contactPrefix.trim().lowercase()) &&
                            cleanTitle.contains(lead.customerName.lowercase()))
                } ?: return@launch // Ignore all personal/non-lead chats!

                // Skip duplicate consecutive notification for same message
                if (matchedLead.lastWhatsAppQuery == messageText) return@launch

                val kbSnippets = dao.getRecentKnowledgeEntries()
                    .take(8)
                    .joinToString("\n") { "Q: ${it.customerQuestionOrObjection} -> A: ${it.recommendedResponse}" }

                val draft = if (prefs.geminiApiKey.isNotBlank()) {
                    try {
                        GeminiAudioAnalyzer.generateWhatsAppReplyDraft(
                            leadName = matchedLead.customerName,
                            productName = matchedLead.productName,
                            callSummary = matchedLead.callSummary,
                            csvRemark = matchedLead.csvRemark,
                            customerQuery = messageText,
                            knowledgeSnippets = kbSnippets,
                            apiKey = prefs.geminiApiKey,
                            model = prefs.geminiModel
                        )
                    } catch (_: Exception) {
                        ""
                    }
                } else ""

                dao.updateWhatsAppQueryAndDraft(matchedLead.phoneKey, messageText, draft)
                if (draft.isNotBlank()) {
                    dao.insertKnowledgeEntry(
                        KnowledgeEntryEntity(
                            phoneKey = matchedLead.phoneKey,
                            customerQuestionOrObjection = messageText,
                            recommendedResponse = draft,
                            callContextSummary = matchedLead.callSummary,
                            sourceType = "WHATSAPP_QUERY"
                        )
                    )
                    NotificationHelper.showFollowUpPopup(
                        context = context,
                        notificationId = ("wa_" + matchedLead.phoneKey).hashCode(),
                        title = "WhatsApp AI Draft Ready • ${matchedLead.formattedContactName}",
                        body = "Query: $messageText\nDraft: $draft"
                    )
                }
            } catch (_: Exception) {
            }
        }
    }
}
