package com.payment.smsforwarder.data.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "form_submissions")
data class FormSubmissionEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "source_name")
    val sourceName: String,

    @ColumnInfo(name = "form_name")
    val formName: String,

    @ColumnInfo(name = "sender_name")
    val senderName: String,

    @ColumnInfo(name = "sender_email")
    val senderEmail: String?,

    @ColumnInfo(name = "sender_phone")
    val senderPhone: String?,

    @ColumnInfo(name = "subject")
    val subject: String,

    @ColumnInfo(name = "message")
    val message: String,

    @ColumnInfo(name = "fields_json")
    val fieldsJson: String,

    @ColumnInfo(name = "attachments_json", defaultValue = "'[]'")
    val attachmentsJson: String = "[]",

    @ColumnInfo(name = "source_url")
    val sourceUrl: String?,

    @ColumnInfo(name = "status")
    val status: String = "NEW",

    @ColumnInfo(name = "is_read")
    val isRead: Boolean = false,

    @ColumnInfo(name = "is_starred")
    val isStarred: Boolean = false,

    @ColumnInfo(name = "notes")
    val notes: String? = null,

    @ColumnInfo(name = "received_at_iso")
    val receivedAtIso: String,

    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long = System.currentTimeMillis()
)
