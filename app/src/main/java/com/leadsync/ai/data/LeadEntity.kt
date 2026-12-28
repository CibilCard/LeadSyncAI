package com.leadsync.ai.data

import androidx.room.Entity
import androidx.room.PrimaryKey

object LeadBucket {
    const val FD_DONE = "FD_DONE"           // Sale Completed / FD payment successful / Card Approved
    const val FD_PENDING = "FD_PENDING"     // Application In-Progress / FD Payment Failed / Refunded / KYC / Bank pending
    const val LINK_SHARED = "LINK_SHARED"   // Link Shared (fresh lead)
    const val REJECTED = "REJECTED"         // Rejected / Declined / Cancelled
    const val EXPIRED = "EXPIRED"           // Lead Expired
}

@Entity(tableName = "leads")
data class LeadEntity(
    @PrimaryKey val phoneKey: String, // Last 10 digits (unique key)
    val leadId: String = "",
    val customerName: String = "",
    val formattedContactName: String = "", // e.g., "Z Ashish Nayak"
    val mobileWithCode: String = "",       // e.g., "+918802157926"
    val productName: String = "",
    val csvLeadStatus: String = "",
    val csvSubStatus: String = "",
    val csvRemark: String = "",
    val leadBucket: String = LeadBucket.LINK_SHARED,
    val leadPayout: String = "0.0",
    val leadStartDate: String = "",
    val leadLastUpdateDate: String = "",
    val daysLeftToExpiry: Int = 0,
    val aging: String = "",
    val advisorName: String = "",
    val contactSynced: Boolean = false,
    val aiSentiment: String = "PENDING",   // PENDING, POSITIVE, NEGATIVE, NEUTRAL, CALLBACK
    val followUpRequired: Boolean = false,
    val followUpDate: String = "",
    val reminderAtMillis: Long = 0L,
    val callSummary: String = "",
    val nextAction: String = "",
    val lastCallFileName: String = "",
    val lastCallTimestamp: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "processed_recordings")
data class ProcessedRecordingEntity(
    @PrimaryKey val fileKey: String, // "filename|size"
    val matchedPhoneKey: String,
    val processedAt: Long = System.currentTimeMillis()
)
