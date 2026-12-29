package com.payment.smsforwarder.ui.inbox

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.data.model.AttachmentItem
import com.payment.smsforwarder.databinding.ItemSubmissionBinding

class SubmissionsAdapter(
    private val onClick: (FormSubmissionEntity) -> Unit
) : ListAdapter<FormSubmissionEntity, SubmissionsAdapter.Holder>(DIFF) {

    class Holder(val binding: ItemSubmissionBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemSubmissionBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val b = holder.binding

        b.unreadDot.visibility = if (item.isRead) View.GONE else View.VISIBLE
        b.formBadge.text = "${item.formName.uppercase()} · ${item.sourceName.uppercase()}"
        b.starIndicator.text = if (item.isStarred) "★" else ""
        b.senderName.text = item.senderName
        b.subjectText.text = item.subject
        b.messagePreview.text = item.message
        val attachments = AttachmentItem.parseList(item.attachmentsJson)
        val attPrefix = when (attachments.size) {
            0 -> null
            1 -> "📎 ${attachments.first().name}"
            else -> "📎 ${attachments.size} files"
        }
        b.contactMeta.text = listOfNotNull(attPrefix, item.senderEmail, item.senderPhone)
            .joinToString(" · ")
            .ifBlank { item.sourceUrl.orEmpty() }

        val relTime = DateUtils.getRelativeTimeSpanString(
            item.createdAtMs,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS
        )
        b.timeText.text = relTime

        b.root.setOnClickListener { onClick(item) }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<FormSubmissionEntity>() {
            override fun areItemsTheSame(a: FormSubmissionEntity, b: FormSubmissionEntity) = a.id == b.id
            override fun areContentsTheSame(a: FormSubmissionEntity, b: FormSubmissionEntity) = a == b
        }
    }
}
