package com.payment.smsforwarder.data.repository

import androidx.lifecycle.LiveData
import com.payment.smsforwarder.data.database.FormSubmissionDao
import com.payment.smsforwarder.data.database.FormSubmissionEntity

class FormSubmissionRepository(private val dao: FormSubmissionDao) {

    fun observeAll(): LiveData<List<FormSubmissionEntity>> = dao.observeAll()
    fun observeActive(): LiveData<List<FormSubmissionEntity>> = dao.observeActive()
    fun observeUnreadCount(): LiveData<Int> = dao.observeUnreadCount()
    fun observeLatest(): LiveData<FormSubmissionEntity?> = dao.observeLatest()
    fun observeById(id: String): LiveData<FormSubmissionEntity?> = dao.observeById(id)

    suspend fun getById(id: String): FormSubmissionEntity? = dao.getById(id)

    /**
     * Inserts new submissions and returns ONLY the ones that were newly inserted
     * (so notifications are fired only once per submission).
     */
    suspend fun insertNew(items: List<FormSubmissionEntity>): List<FormSubmissionEntity> {
        val inserted = mutableListOf<FormSubmissionEntity>()
        for (item in items) {
            val rowId = dao.insertIgnore(item)
            if (rowId != -1L) {
                inserted.add(item)
            }
        }
        return inserted
    }

    suspend fun setRead(id: String, isRead: Boolean) = dao.setRead(id, isRead)
    suspend fun setStarred(id: String, starred: Boolean) = dao.setStarred(id, starred)
    suspend fun setStatus(id: String, status: String) = dao.setStatus(id, status)
    suspend fun setNotes(id: String, notes: String?) = dao.setNotes(id, notes)
    suspend fun deleteById(id: String) = dao.deleteById(id)
    suspend fun clearArchived(): Int = dao.clearArchived()
}
