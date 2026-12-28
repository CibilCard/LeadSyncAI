package com.leadsync.ai.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LeadDao {
    // Always show LATEST leads first by Lead Start Date!
    @Query("SELECT * FROM leads ORDER BY leadStartEpochMillis DESC, updatedAt DESC")
    fun observeAllLeads(): Flow<List<LeadEntity>>

    @Query("SELECT * FROM leads ORDER BY leadStartEpochMillis DESC")
    suspend fun getAllLeads(): List<LeadEntity>

    @Query("SELECT * FROM leads WHERE phoneKey = :phoneKey LIMIT 1")
    suspend fun getLeadByPhone(phoneKey: String): LeadEntity?

    @Query("SELECT * FROM leads WHERE contactSynced = 0")
    suspend fun getUnsyncedLeads(): List<LeadEntity>

    @Query("SELECT * FROM leads WHERE followUpRequired = 1 OR aiSentiment = 'POSITIVE' OR aiSentiment = 'CALLBACK' ORDER BY updatedAt DESC")
    suspend fun getFollowUpAndPositiveLeads(): List<LeadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLeads(leads: List<LeadEntity>)

    @Query("UPDATE leads SET contactSynced = 1, updatedAt = :ts WHERE phoneKey = :phoneKey")
    suspend fun markContactSynced(phoneKey: String, ts: Long = System.currentTimeMillis())

    @Query("UPDATE leads SET welcomePending = :pending, updatedAt = :ts WHERE phoneKey = :phoneKey")
    suspend fun setWelcomePending(phoneKey: String, pending: Boolean, ts: Long = System.currentTimeMillis())

    @Query("UPDATE leads SET welcomePending = 0 WHERE welcomePending = 1")
    suspend fun clearAllWelcomePending()

    @Query("UPDATE leads SET manualNote = :note, updatedAt = :ts WHERE phoneKey = :phoneKey")
    suspend fun updateManualNote(phoneKey: String, note: String, ts: Long = System.currentTimeMillis())

    @Query(
        """
        UPDATE leads SET
            aiSentiment = :sentiment,
            followUpRequired = :followUpRequired,
            followUpDate = :followUpDate,
            callSummary = :summary,
            nextAction = :nextAction,
            suggestedWhatsAppReply = :suggestedReply,
            lastCallFileName = :fileName,
            lastCallTimestamp = :callTs,
            updatedAt = :updatedAt
        WHERE phoneKey = :phoneKey
        """
    )
    suspend fun updateCallAnalysis(
        phoneKey: String,
        sentiment: String,
        followUpRequired: Boolean,
        followUpDate: String,
        summary: String,
        nextAction: String,
        suggestedReply: String,
        fileName: String,
        callTs: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE leads SET lastWhatsAppQuery = :query, suggestedWhatsAppReply = :reply, updatedAt = :ts WHERE phoneKey = :phoneKey")
    suspend fun updateWhatsAppQueryAndDraft(phoneKey: String, query: String, reply: String, ts: Long = System.currentTimeMillis())

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertKnowledgeEntry(entry: KnowledgeEntryEntity)

    @Query("SELECT * FROM knowledge_base ORDER BY createdAt DESC LIMIT 50")
    suspend fun getRecentKnowledgeEntries(): List<KnowledgeEntryEntity>

    @Query("SELECT * FROM knowledge_base ORDER BY createdAt DESC")
    suspend fun getAllKnowledgeEntries(): List<KnowledgeEntryEntity>

    @Query(
        """
        UPDATE leads SET
            followUpRequired = :required,
            followUpDate = :dateLabel,
            reminderAtMillis = :reminderMillis,
            updatedAt = :updatedAt
        WHERE phoneKey = :phoneKey
        """
    )
    suspend fun updateFollowUpReminder(
        phoneKey: String,
        required: Boolean,
        dateLabel: String,
        reminderMillis: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("SELECT EXISTS(SELECT 1 FROM processed_recordings WHERE fileKey = :fileKey)")
    suspend fun isRecordingProcessed(fileKey: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markRecordingProcessed(item: ProcessedRecordingEntity)
}
