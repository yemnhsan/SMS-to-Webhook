package com.payment.smsforwarder.ui.inbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.data.model.AttachmentItem
import com.payment.smsforwarder.databinding.ActivitySubmissionDetailBinding
import com.payment.smsforwarder.databinding.ItemAttachmentBinding
import com.payment.smsforwarder.util.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SubmissionDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySubmissionDetailBinding
    private lateinit var app: GatewayApp
    private var current: FormSubmissionEntity? = null
    private var lastRenderedAttachmentsJson: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GatewayApp
        // Allow screenshots on message detail screen so users can capture & save messages
        SecurityGuard.applyScreenSecurity(this, false)

        binding = ActivitySubmissionDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val id = intent.getStringExtra(EXTRA_SUBMISSION_ID).orEmpty()
        if (id.isBlank()) {
            finish()
            return
        }

        // Automatically mark read when opened
        lifecycleScope.launch {
            val existing = app.inboxRepository.getById(id)
            if (existing != null && !existing.isRead) {
                app.inboxRepository.setRead(id, true)
                app.inboxClient.updateRemoteSubmission(app.deviceId, id, isRead = true)
            }
        }

        app.inboxRepository.observeById(id).observe(this) { item ->
            if (item == null) return@observe
            current = item
            bindSubmission(item)
        }

        binding.btnSaveScreenshot.setOnClickListener { saveScreenshotToGallery() }
        binding.btnReplyEmail.setOnClickListener { replyViaEmail() }
        binding.btnCallSender.setOnClickListener { callSender() }
        binding.btnToggleStar.setOnClickListener { toggleStar() }
        binding.btnCopyAll.setOnClickListener { copyAll() }
        binding.btnArchive.setOnClickListener { toggleArchive() }
        binding.btnDelete.setOnClickListener { confirmDelete() }
    }

    private fun bindSubmission(item: FormSubmissionEntity) {
        binding.detailBadge.text = "${item.formName.uppercase()} · ${item.sourceName.uppercase()} · ${item.status}"
        binding.detailSubject.text = item.subject
        binding.detailSender.text = "From: ${item.senderName}"

        if (!item.senderEmail.isNullOrBlank()) {
            binding.detailEmail.visibility = View.VISIBLE
            binding.detailEmail.text = "Email: ${item.senderEmail}"
            binding.btnReplyEmail.isEnabled = true
        } else {
            binding.detailEmail.visibility = View.GONE
            binding.btnReplyEmail.isEnabled = false
        }

        if (!item.senderPhone.isNullOrBlank()) {
            binding.detailPhone.visibility = View.VISIBLE
            binding.detailPhone.text = "Phone: ${item.senderPhone}"
            binding.btnCallSender.isEnabled = true
        } else {
            binding.detailPhone.visibility = View.GONE
            binding.btnCallSender.isEnabled = false
        }

        val srcLine = item.sourceUrl?.takeIf { it.isNotBlank() }?.let { "\nSource: $it" } ?: ""
        binding.detailTime.text = "Received: ${item.receivedAtIso}$srcLine"
        binding.detailMessage.text = item.message

        binding.btnToggleStar.text = if (item.isStarred) "UNSTAR ★" else "STAR ☆"
        binding.btnArchive.text = if (item.status == "ARCHIVED") "UNARCHIVE" else "ARCHIVE"

        // Render attachments (pictures & files) once per change
        if (lastRenderedAttachmentsJson != item.attachmentsJson) {
            lastRenderedAttachmentsJson = item.attachmentsJson
            renderAttachments(AttachmentItem.parseList(item.attachmentsJson))
        }

        val fieldsText = formatCustomFields(item.fieldsJson)
        if (fieldsText.isNotBlank()) {
            binding.customFieldsLabel.visibility = View.VISIBLE
            binding.customFieldsCard.visibility = View.VISIBLE
            binding.detailFieldsText.text = fieldsText
        } else {
            binding.customFieldsLabel.visibility = View.GONE
            binding.customFieldsCard.visibility = View.GONE
        }
    }

    private fun renderAttachments(attachments: List<AttachmentItem>) {
        binding.attachmentsContainer.removeAllViews()
        if (attachments.isEmpty()) {
            binding.attachmentsSectionLabel.visibility = View.GONE
            binding.attachmentsContainer.visibility = View.GONE
            return
        }

        binding.attachmentsSectionLabel.visibility = View.VISIBLE
        binding.attachmentsContainer.visibility = View.VISIBLE
        val inflater = LayoutInflater.from(this)

        for (att in attachments) {
            val cardBinding = ItemAttachmentBinding.inflate(inflater, binding.attachmentsContainer, false)
            cardBinding.attachmentFileName.text = att.name
            val sizeStr = att.formattedSize()
            cardBinding.attachmentMeta.text = listOfNotNull(
                att.mimeType.takeIf { it.isNotBlank() },
                sizeStr.takeIf { it.isNotBlank() }
            ).joinToString(" · ")

            // Auto-load inline preview for image attachments
            if (att.isImage()) {
                cardBinding.attachmentPreviewImage.visibility = View.VISIBLE
                lifecycleScope.launch {
                    val file = app.inboxClient.downloadAttachment(app.deviceId, att, cacheDir)
                    if (file != null) {
                        val bmp = withContext(Dispatchers.IO) { decodeSampledBitmap(file, 1080, 720) }
                        if (bmp != null && !isFinishing) {
                            cardBinding.attachmentPreviewImage.setImageBitmap(bmp)
                        }
                    }
                }
            }

            cardBinding.btnOpenAttachment.setOnClickListener {
                openOrShareAttachment(att, share = false)
            }
            cardBinding.btnShareAttachment.setOnClickListener {
                openOrShareAttachment(att, share = true)
            }
            cardBinding.attachmentPreviewImage.setOnClickListener {
                openOrShareAttachment(att, share = false)
            }

            binding.attachmentsContainer.addView(cardBinding.root)
        }
    }

    private fun openOrShareAttachment(att: AttachmentItem, share: Boolean) {
        Toast.makeText(this, "Loading ${att.name}...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val file = app.inboxClient.downloadAttachment(app.deviceId, att, cacheDir)
            if (file == null) {
                Toast.makeText(
                    this@SubmissionDetailActivity,
                    "Could not download ${att.name}. Check connection.",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            val uri = FileProvider.getUriForFile(
                this@SubmissionDetailActivity,
                "$packageName.fileprovider",
                file
            )
            val mime = att.mimeType.ifBlank { "*/*" }
            val intent = if (share) {
                Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            try {
                startActivity(Intent.createChooser(intent, if (share) "Share / Save ${att.name}" else "Open ${att.name}"))
            } catch (_: Exception) {
                Toast.makeText(
                    this@SubmissionDetailActivity,
                    "No app found to open $mime",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun decodeSampledBitmap(file: File, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            var inSampleSize = 1
            if (opts.outHeight > reqHeight || opts.outWidth > reqWidth) {
                val halfH = opts.outHeight / 2
                val halfW = opts.outWidth / 2
                while ((halfH / inSampleSize) >= reqHeight && (halfW / inSampleSize) >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: Exception) {
            null
        }
    }

    private fun formatCustomFields(json: String): String {
        return try {
            val type = object : TypeToken<Map<String, String>>() {}.type
            val map: Map<String, String> = Gson().fromJson(json, type) ?: emptyMap()
            map.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        } catch (_: Exception) {
            json
        }
    }

    private fun replyViaEmail() {
        val email = current?.senderEmail ?: return
        val subject = "Re: ${current?.subject.orEmpty()}"
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:${Uri.encode(email)}?subject=${Uri.encode(subject)}")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No email app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun callSender() {
        val phone = current?.senderPhone ?: return
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone)}"))
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No dialer app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleStar() {
        val item = current ?: return
        val next = !item.isStarred
        lifecycleScope.launch {
            app.inboxRepository.setStarred(item.id, next)
            app.inboxClient.updateRemoteSubmission(app.deviceId, item.id, isStarred = next)
        }
    }

    private fun toggleArchive() {
        val item = current ?: return
        val nextStatus = if (item.status == "ARCHIVED") "READ" else "ARCHIVED"
        lifecycleScope.launch {
            app.inboxRepository.setStatus(item.id, nextStatus)
            app.inboxClient.updateRemoteSubmission(app.deviceId, item.id, status = nextStatus)
            Toast.makeText(
                this@SubmissionDetailActivity,
                if (nextStatus == "ARCHIVED") "Archived" else "Moved back to inbox",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun saveScreenshotToGallery() {
        val targetView = binding.screenshotCaptureArea
        if (targetView.width <= 0 || targetView.height <= 0) {
            Toast.makeText(this, "Message not ready yet, try again", Toast.LENGTH_SHORT).show()
            return
        }

        val bitmap = Bitmap.createBitmap(targetView.width, targetView.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        targetView.draw(canvas)

        val safeSender = (current?.senderName ?: "message")
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .take(24)
        val fileName = "msg_${safeSender}_${System.currentTimeMillis()}.png"

        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(
                                MediaStore.Images.Media.RELATIVE_PATH,
                                Environment.DIRECTORY_PICTURES + "/PaymentWebGateway"
                            )
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            ?: return@withContext false
                        contentResolver.openOutputStream(uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        contentResolver.update(uri, values, null, null)
                        true
                    } else {
                        @Suppress("DEPRECATION")
                        val dir = File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                            "PaymentWebGateway"
                        ).apply { mkdirs() }
                        val outFile = File(dir, fileName)
                        outFile.outputStream().use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                        MediaScannerConnection.scanFile(
                            this@SubmissionDetailActivity,
                            arrayOf(outFile.absolutePath),
                            arrayOf("image/png"),
                            null
                        )
                        true
                    }
                } catch (_: Exception) {
                    false
                } finally {
                    bitmap.recycle()
                }
            }

            Toast.makeText(
                this@SubmissionDetailActivity,
                if (saved) "Screenshot saved to Gallery (Pictures/PaymentWebGateway)" else "Could not save screenshot",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun copyAll() {
        val item = current ?: return
        val summary = buildString {
            appendLine("${item.formName} (${item.sourceName})")
            appendLine("Subject: ${item.subject}")
            appendLine("From: ${item.senderName}")
            item.senderEmail?.let { appendLine("Email: $it") }
            item.senderPhone?.let { appendLine("Phone: $it") }
            appendLine("Time: ${item.receivedAtIso}")
            appendLine()
            appendLine(item.message)
            val fields = formatCustomFields(item.fieldsJson)
            if (fields.isNotBlank()) {
                appendLine()
                appendLine("--- Fields ---")
                appendLine(fields)
            }
        }
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Website Submission", summary))
        Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
    }

    private fun confirmDelete() {
        val item = current ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete Submission?")
            .setMessage("This removes the submission and its attachments from your phone (and server if connected).")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    app.inboxRepository.deleteById(item.id)
                    app.inboxClient.deleteRemoteSubmission(app.deviceId, item.id)
                    finish()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        const val EXTRA_SUBMISSION_ID = "submission_id"
    }
}
