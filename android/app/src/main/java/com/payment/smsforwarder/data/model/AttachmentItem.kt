package com.payment.smsforwarder.data.model

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken

data class AttachmentItem(
    val id: String,
    val name: String,
    @SerializedName("mime_type")
    val mimeType: String,
    val size: Long = 0L,
    val url: String
) {
    fun isImage(): Boolean {
        val m = mimeType.lowercase()
        if (m.startsWith("image/")) return true
        val lowerName = name.lowercase()
        return lowerName.endsWith(".jpg") ||
            lowerName.endsWith(".jpeg") ||
            lowerName.endsWith(".png") ||
            lowerName.endsWith(".webp") ||
            lowerName.endsWith(".gif")
    }

    fun formattedSize(): String {
        if (size <= 0L) return ""
        return when {
            size < 1024 -> "${size} B"
            size < 1024 * 1024 -> "${"%.1f".format(size / 1024.0)} KB"
            else -> "${"%.2f".format(size / (1024.0 * 1024.0))} MB"
        }
    }

    companion object {
        private val gson = Gson()
        private val listType = object : TypeToken<List<AttachmentItem>>() {}.type

        fun parseList(json: String?): List<AttachmentItem> {
            if (json.isNullOrBlank() || json == "[]") return emptyList()
            return try {
                gson.fromJson<List<AttachmentItem>>(json, listType) ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun toJson(list: List<AttachmentItem>): String = gson.toJson(list)
    }
}
