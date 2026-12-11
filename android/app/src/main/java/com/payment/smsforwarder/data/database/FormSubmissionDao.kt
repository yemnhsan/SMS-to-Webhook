package com.payment.smsforwarder.data.database

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface FormSubmissionDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(submission: FormSubmissionEntity): Long

    @Query("SELECT * FROM form_submissions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): FormSubmissionEntity?

    @Query("SELECT * FROM form_submissions WHERE id = :id LIMIT 1")
    fun observeById(id: String): LiveData<FormSubmissionEntity?>

    @Query("SELECT * FROM form_submissions WHERE status != 'ARCHIVED' ORDER BY created_at_ms DESC")
    fun observeActive(): LiveData<List<FormSubmissionEntity>>

    @Query("SELECT * FROM form_submissions ORDER BY created_at_ms DESC")
    fun observeAll(): LiveData<List<FormSubmissionEntity>>

    @Query("SELECT COUNT(*) FROM form_submissions WHERE is_read = 0 AND status != 'ARCHIVED'")
    fun observeUnreadCount(): LiveData<Int>

    @Query("SELECT * FROM form_submissions WHERE status != 'ARCHIVED' ORDER BY created_at_ms DESC LIMIT 1")
    fun observeLatest(): LiveData<FormSubmissionEntity?>

    @Query("UPDATE form_submissions SET is_read = :isRead, status = CASE WHEN :isRead = 1 AND status = 'NEW' THEN 'READ' ELSE status END, updated_at_ms = :updatedAt WHERE id = :id")
    suspend fun setRead(id: String, isRead: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE form_submissions SET is_starred = :starred, updated_at_ms = :updatedAt WHERE id = :id")
    suspend fun setStarred(id: String, starred: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE form_submissions SET status = :status, is_read = CASE WHEN :status != 'NEW' THEN 1 ELSE is_read END, updated_at_ms = :updatedAt WHERE id = :id")
    suspend fun setStatus(id: String, status: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE form_submissions SET notes = :notes, updated_at_ms = :updatedAt WHERE id = :id")
    suspend fun setNotes(id: String, notes: String?, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM form_submissions WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM form_submissions WHERE status = 'ARCHIVED'")
    suspend fun clearArchived(): Int
}
