package com.example.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.ForwardLog
import com.example.data.model.ForwardStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface ForwardLogDao {
    @Query("SELECT * FROM forward_logs WHERE messageFingerprint = :fingerprint AND recipientPhone = :phone AND receivedTimestamp = :sourceTimestamp ORDER BY id DESC LIMIT 1")
    suspend fun findCapture(fingerprint: String, phone: String, sourceTimestamp: Long): ForwardLog?

    // The full signed packet fingerprint includes the source timestamp, unlike v10's arrival column.
    @Query("SELECT * FROM forward_logs WHERE messageFingerprint = :fingerprint AND recipientPhone = :phone ORDER BY id DESC LIMIT 1")
    suspend fun findRelayCapture(fingerprint: String, phone: String): ForwardLog?

    @Query("UPDATE forward_logs SET encryptedBody = NULL, signature = NULL WHERE receivedTimestamp < :cutoff AND encryptedBody IS NOT NULL")
    suspend fun clearExpiredPayloads(cutoff: Long): Int
    @Query("SELECT * FROM forward_logs ORDER BY receivedTimestamp DESC")
    fun getAllLogs(): Flow<List<ForwardLog>>

    @Query("SELECT * FROM forward_logs WHERE status = :status OR (:status = 'PENDING' AND status IN ('SMS_DISPATCHED', 'SMS_SENT', 'SMS_DELIVERED')) ORDER BY receivedTimestamp DESC")
    fun getLogsByStatus(status: ForwardStatus): Flow<List<ForwardLog>>

    @Query("SELECT * FROM forward_logs WHERE id = :id")
    suspend fun getLogById(id: Long): ForwardLog?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: ForwardLog): Long

    @Update
    suspend fun updateLog(log: ForwardLog)

    @Delete
    suspend fun deleteLog(log: ForwardLog)

    @Query("DELETE FROM forward_logs")
    suspend fun clearAllLogs()

    @Query("SELECT * FROM forward_logs WHERE (sender LIKE '%' || :senderQuery || '%' OR matchedRuleLabel LIKE '%' || :senderQuery || '%') AND receivedTimestamp >= :minTimestamp ORDER BY receivedTimestamp DESC")
    suspend fun getLogsForSenderSince(senderQuery: String, minTimestamp: Long): List<ForwardLog>

    @Query("SELECT * FROM forward_logs WHERE (sender LIKE '%' || :senderQuery || '%' OR matchedRuleLabel LIKE '%' || :senderQuery || '%') ORDER BY ABS(receivedTimestamp - :targetTimestamp) ASC LIMIT 1")
    suspend fun getClosestLogForSender(senderQuery: String, targetTimestamp: Long): ForwardLog?

    @Query("SELECT * FROM forward_logs ORDER BY receivedTimestamp DESC LIMIT 1")
    suspend fun getLatestLog(): ForwardLog?

    @Query("SELECT COUNT(*) FROM forward_logs")
    fun getTotalLogsCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM forward_logs WHERE status = 'SUCCESS'")
    fun getSuccessCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM forward_logs WHERE status = 'FAILED'")
    fun getFailedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM forward_logs WHERE status = 'SKIPPED'")
    fun getSkippedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM forward_logs WHERE status IN ('PENDING', 'SMS_DISPATCHED') OR (status IN ('SMS_SENT', 'SMS_DELIVERED') AND encryptedBody IS NOT NULL)")
    fun getPendingCount(): Flow<Int>

    @Query("SELECT COALESCE(MAX(id), 0) FROM forward_logs")
    suspend fun lastLogId(): Long

    @Query("SELECT id FROM forward_logs WHERE id > :after AND id <= :through AND status IN ('PENDING', 'FAILED', 'SMS_DISPATCHED', 'SMS_SENT', 'SMS_DELIVERED') AND encryptedBody IS NOT NULL ORDER BY id LIMIT :limit")
    suspend fun getRecoveryPage(after: Long, through: Long, limit: Int): List<Long>

    @Query("SELECT COUNT(*) FROM forward_logs WHERE status = 'FAILED'")
    suspend fun getFailedLogsCountDirect(): Int

    @Query("UPDATE forward_logs SET status = :status, forwardedTimestamp = :observedAt, responseSummary = :summary, errorMessage = :error WHERE id = :id AND lastRetryTimestamp = :attemptAt AND status IN ('SMS_DISPATCHED', 'SMS_SENT')")
    suspend fun recordSmsResult(id: Long, attemptAt: Long, status: ForwardStatus, observedAt: Long, summary: String?, error: String?): Int

    @Query("DELETE FROM forward_logs WHERE status = 'SUCCESS' AND receivedTimestamp < :cutoffTimestamp")
    suspend fun deleteOldSuccessfulLogs(cutoffTimestamp: Long): Int
}
