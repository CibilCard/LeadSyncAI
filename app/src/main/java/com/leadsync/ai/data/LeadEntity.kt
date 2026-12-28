package com.leadsync.ai.data

import androidx.room.Entity
import androidx.room.PrimaryKey

object LeadBucket {
    const val SALE_COMPLETED = "SALE_COMPLETED" // Sale Completed OR Card Approved
    const val FD_CREATED = "FD_CREATED"         // FD payment successful (Activation/Next steps pending)
    const val FD_PENDING = "FD_PENDING"         // Application In-Progress / FD Payment Failed / Refunded / KYC / Bank pending
    const val LINK_SHARED = "LINK_SHARED"       // Link Shared (fresh lead)
    const val REJECTED = "REJECTED"             // Rejected / Declined / Cancelled
    const val EXPIRED = "EXPIRED"               // Lead Expired
}

@Entity(tableName = "leads")
data class LeadEntity(
    @PrimaryKey val phoneKey: String,           // Last 10 digits (unique key)
    val leadId: String = "",
    val customerName: String = "",
    val formattedContactName: String = "",      // e.g., "Z Ashish Nayak"
    val mobileWithCode: String = "",            // e.g., "+918802157926"
    val productName: String = "",
    val csvLeadStatus: String = "",
    val csvSubStatus: String = "",
    val csvRemark: String = "",
    val leadBucket: String = LeadBucket.LINK_SHARED,
    val leadPayout: String = "0.0",
    val leadStartDate: String = "",
    val leadStartEpochMillis: Long = 0L,        // Used to sort LATEST leads first!
    val leadLastUpdateDate: String = "",
    val daysLeftToExpiry: Int = 0,
    val aging: String = "",
    val advisorName: String = "",
    val contactSynced: Boolean = false,
    val welcomePending: Boolean = true,         // True for newly imported leads until Welcome WhatsApp sent
    val importedBatchDate: String = "",         // e.g. "29 Dec 2026"
    val aiSentiment: String = "PENDING",        // PENDING, POSITIVE, NEGATIVE, NEUTRAL, CALLBACK
    val followUpRequired: Boolean = false,
    val followUpDate: String = "",
    val reminderAtMillis: Long = 0L,
    val callSummary: String = "",
    val nextAction: String = "",
    val manualNote: String = "",
    val lastWhatsAppQuery: String = "",
    val suggestedWhatsAppReply: String = "",
    val lastCallFileName: String = "",
    val lastCallTimestamp: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "processed_recordings")
data class ProcessedRecordingEntity(
    @PrimaryKey val fileKey: String,
    val matchedPhoneKey: String,
    val processedAt: Long = System.currentTimeMillis()
)


@Entity(tableName = "knowledge_base")
data class KnowledgeEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val phoneKey: String,
    val customerQuestionOrObjection: String,
    val recommendedResponse: String,
    val callContextSummary: String,
    val sourceType: String, // "CALL_ANALYSIS" or "WHATSAPP_QUERY"
    val createdAt: Long = System.currentTimeMillis()
)
