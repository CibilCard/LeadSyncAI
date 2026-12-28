package com.leadsync.ai.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LeadDao {
    @Query("SELECT * FROM leads ORDER BY updatedAt DESC")
    fun observeAllLeads(): Flow<List<LeadEntity>>

    @Query("SELECT * FROM leads")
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

    @Query(
        """
        UPDATE leads SET
            aiSentiment = :sentiment,
            followUpRequired = :followUpRequired,
            followUpDate = :followUpDate,
            callSummary = :summary,
            nextAction = :nextAction,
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
        fileName: String,
        callTs: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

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
