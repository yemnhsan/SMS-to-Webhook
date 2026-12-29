package com.payment.smsforwarder.network

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.data.model.AttachmentItem
import com.payment.smsforwarder.data.model.ConnectionStateStore
import com.payment.smsforwarder.data.model.WebsiteSlot
import com.payment.smsforwarder.data.prefs.SecureSettings
import com.payment.smsforwarder.util.AppConstants
import com.payment.smsforwarder.util.HmacSigner
import com.payment.smsforwarder.util.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Universal Website Form Inbox client (Website -> Phone).
 *
 * Works out of the box with:
 *  1) The included server (/inbox/submissions & /inbox/stream) using HMAC device auth
 *  2) ANY custom website backend JSON API (returning either a JSON array or an object
 *     with `submissions`, `data`, `items`, `messages`, or `entries`) using Bearer/API Key/None.
 */
class InboxClient(
    private val settings: SecureSettings,
    private val connectionState: ConnectionStateStore? = null
) {

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val sseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // infinite stream read
        .retryOnConnectionFailure(true)
        .build()

    sealed class FetchResult {
        data class Success(
            val submissions: List<FormSubmissionEntity>,
            val serverTimeIso: String?
        ) : FetchResult()

        data class Failure(val message: String, val httpCode: Int? = null) : FetchResult()
    }

    /**
     * Fetches submissions across ALL configured websites (max 2) into the same unified inbox.
     */
    suspend fun fetchSubmissions(deviceId: String, sinceIso: String? = null): FetchResult =
        withContext(Dispatchers.IO) {
            val slots = settings.configuredWebsites()
            if (slots.isEmpty()) {
                return@withContext FetchResult.Failure("No websites configured (0/${SecureSettings.MAX_WEBSITES})")
            }

            connectionState?.markWebsiteConnecting()
            val merged = mutableListOf<FormSubmissionEntity>()
            var latestServerTime: String? = null
            var anySuccess = false
            var lastError = "Network error"
            var lastCode: Int? = null

            for (slot in slots) {
                val effectiveSince = sinceIso ?: slot.lastSyncIso.takeIf { it.isNotBlank() }
                when (val res = fetchSubmissionsForSlot(deviceId, slot, effectiveSince, updateGlobalState = false)) {
                    is FetchResult.Success -> {
                        anySuccess = true
                        merged.addAll(res.submissions)
                        if (!res.serverTimeIso.isNullOrBlank()) {
                            latestServerTime = res.serverTimeIso
                            settings.updateSlotLastSync(slot.slotIndex, res.serverTimeIso)
                        }
                    }
                    is FetchResult.Failure -> {
                        lastError = "${slot.displayName()}: ${res.message}"
                        lastCode = res.httpCode
                    }
                }
            }

            if (anySuccess) {
                connectionState?.markWebsiteConnected(isLiveStream = false)
                FetchResult.Success(merged, latestServerTime)
            } else {
                connectionState?.markWebsiteError(lastError)
                FetchResult.Failure(lastError, lastCode)
            }
        }

    suspend fun fetchSubmissionsForSlot(
        deviceId: String,
        slot: WebsiteSlot,
        sinceIso: String? = null,
        updateGlobalState: Boolean = true
    ): FetchResult = withContext(Dispatchers.IO) {
        val baseUrl = slot.inboxUrl
        val urlError = SecurityGuard.validateEndpointUrl(baseUrl, settings.requireHttps)
        if (urlError != null) {
            return@withContext FetchResult.Failure(urlError)
        }

        val parsedUrl = baseUrl.toHttpUrlOrNull()
            ?: return@withContext FetchResult.Failure("Invalid Website Inbox URL")

        val finalUrl = if (!sinceIso.isNullOrBlank()) {
            parsedUrl.newBuilder().addQueryParameter("since", sinceIso).build()
        } else {
            parsedUrl
        }

        val requestBuilder = Request.Builder().url(finalUrl).get()
        val authError = applyAuthHeadersForSlot(
            builder = requestBuilder,
            method = "GET",
            url = finalUrl.encodedPath + (finalUrl.encodedQuery?.let { "?$it" } ?: ""),
            bodyJson = null,
            deviceId = deviceId,
            authMode = slot.authMode,
            authToken = slot.authToken
        )
        if (authError != null) {
            return@withContext FetchResult.Failure(authError)
        }

        try {
            if (updateGlobalState) connectionState?.markWebsiteConnecting()
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val err = "HTTP ${response.code}: ${raw.take(200).ifBlank { response.message }}"
                    if (updateGlobalState) connectionState?.markWebsiteError(err)
                    return@withContext FetchResult.Failure(err, response.code)
                }
                val (rawItems, serverTime) = parseSubmissionsPayload(raw)
                val siteLabel = slot.displayName()
                val tagged = rawItems.map { item ->
                    if (item.sourceName.isBlank() || item.sourceName == "Website Form") {
                        item.copy(sourceName = siteLabel)
                    } else {
                        item
                    }
                }
                if (updateGlobalState) connectionState?.markWebsiteConnected(isLiveStream = false)
                FetchResult.Success(tagged, serverTime)
            }
        } catch (e: Exception) {
            val err = e.message ?: "Network error"
            if (updateGlobalState) connectionState?.markWebsiteError(err)
            FetchResult.Failure(err)
        }
    }

    suspend fun updateRemoteSubmission(
        deviceId: String,
        submissionId: String,
        isRead: Boolean? = null,
        isStarred: Boolean? = null,
        status: String? = null,
        notes: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val baseUrl = settings.webInboxUrl.trimEnd('/')
        if (SecurityGuard.validateEndpointUrl(baseUrl, settings.requireHttps) != null) return@withContext false

        val targetUrl = "$baseUrl/$submissionId"
        val bodyObj = JsonObject().apply {
            isRead?.let { addProperty("is_read", it) }
            isStarred?.let { addProperty("is_starred", it) }
            status?.let { addProperty("status", it) }
            notes?.let { addProperty("notes", it) }
        }
        val bodyJson = gson.toJson(bodyObj)
        val parsed = targetUrl.toHttpUrlOrNull() ?: return@withContext false

        val reqBuilder = Request.Builder()
            .url(parsed)
            .patch(bodyJson.toRequestBody(jsonMediaType))

        if (applyAuthHeaders(reqBuilder, "PATCH", parsed.encodedPath, bodyJson, deviceId) != null) {
            return@withContext false
        }

        try {
            httpClient.newCall(reqBuilder.build()).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun deleteRemoteSubmission(deviceId: String, submissionId: String): Boolean =
        withContext(Dispatchers.IO) {
            val baseUrl = settings.webInboxUrl.trimEnd('/')
            if (SecurityGuard.validateEndpointUrl(baseUrl, settings.requireHttps) != null) return@withContext false

            val targetUrl = "$baseUrl/$submissionId"
            val parsed = targetUrl.toHttpUrlOrNull() ?: return@withContext false
            val reqBuilder = Request.Builder().url(parsed).delete()

            if (applyAuthHeaders(reqBuilder, "DELETE", parsed.encodedPath, null, deviceId) != null) {
                return@withContext false
            }

            try {
                httpClient.newCall(reqBuilder.build()).execute().use { it.isSuccessful }
            } catch (_: Exception) {
                false
            }
        }

    /**
     * Resolves an attachment URL (absolute or server-relative like /inbox/attachments/att_123)
     * and downloads it into cacheDir/attachments/ using the configured auth headers when
     * targeting the connected inbox server.
     */
    suspend fun downloadAttachment(
        deviceId: String,
        attachment: AttachmentItem,
        cacheDir: File
    ): File? = withContext(Dispatchers.IO) {
        val attachmentsDir = File(cacheDir, "attachments").apply { mkdirs() }
        val safeName = attachment.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(80)
        val outFile = File(attachmentsDir, "${attachment.id.take(36)}_$safeName")
        if (outFile.exists() && outFile.length() > 0L) {
            return@withContext outFile
        }

        val resolvedUrl = resolveAttachmentUrl(attachment.url) ?: return@withContext null
        if (SecurityGuard.validateEndpointUrl(resolvedUrl, settings.requireHttps) != null) {
            return@withContext null
        }

        val parsed = resolvedUrl.toHttpUrlOrNull() ?: return@withContext null
        val reqBuilder = Request.Builder().url(parsed).get()

        // Apply device auth headers when requesting from the configured inbox host
        val inboxHost = settings.webInboxUrl.toHttpUrlOrNull()?.host
        if (inboxHost != null && parsed.host.equals(inboxHost, ignoreCase = true)) {
            val pathAndQuery = parsed.encodedPath + (parsed.encodedQuery?.let { "?$it" } ?: "")
            applyAuthHeaders(reqBuilder, "GET", pathAndQuery, null, deviceId)
        }

        try {
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body ?: return@withContext null
                body.byteStream().use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                if (outFile.length() > 0L) outFile else null
            }
        } catch (_: Exception) {
            outFile.delete()
            null
        }
    }

    private fun resolveAttachmentUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val base = settings.webInboxUrl.toHttpUrlOrNull() ?: return null
        val portPart = if ((base.scheme == "https" && base.port == 443) ||
            (base.scheme == "http" && base.port == 80)
        ) "" else ":${base.port}"
        val pathPart = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return "${base.scheme}://${base.host}$portPart$pathPart"
    }

    /**
     * Opens a blocking SSE stream for a specific website slot (call on Dispatchers.IO).
     */
    fun createSseCall(deviceId: String, slot: WebsiteSlot = settings.getWebsiteSlot(0)): Call? {
        val streamUrl = slot.resolvedStreamUrl()
        if (streamUrl.isBlank()) return null
        if (SecurityGuard.validateEndpointUrl(streamUrl, settings.requireHttps) != null) return null

        val parsed = streamUrl.toHttpUrlOrNull() ?: return null
        val reqBuilder = Request.Builder()
            .url(parsed)
            .header("Accept", "text/event-stream")
            .get()

        val pathAndQuery = parsed.encodedPath + (parsed.encodedQuery?.let { "?$it" } ?: "")
        if (applyAuthHeadersForSlot(reqBuilder, "GET", pathAndQuery, null, deviceId, slot.authMode, slot.authToken) != null) {
            return null
        }

        return sseClient.newCall(reqBuilder.build())
    }

    fun readSseLoop(
        call: Call,
        onConnected: () -> Unit = {},
        onSubmission: (FormSubmissionEntity) -> Unit
    ) {
        call.execute().use { response ->
            if (!response.isSuccessful) {
                connectionState?.markWebsiteError("Stream HTTP ${response.code}")
                return
            }
            connectionState?.markWebsiteConnected(isLiveStream = true, extraDetail = "Live stream connected")
            onConnected()
            val body = response.body ?: return
            val reader = BufferedReader(InputStreamReader(body.byteStream()))
            var currentEvent = ""
            val dataLines = StringBuilder()

            while (!call.isCanceled()) {
                val line = reader.readLine() ?: break
                when {
                    line.startsWith("event:") -> {
                        currentEvent = line.removePrefix("event:").trim()
                    }
                    line.startsWith("data:") -> {
                        if (dataLines.isNotEmpty()) dataLines.append('\n')
                        dataLines.append(line.removePrefix("data:").trim())
                    }
                    line.isEmpty() -> {
                        if (currentEvent == "submission" && dataLines.isNotEmpty()) {
                            parseSingleSubmission(dataLines.toString())?.let(onSubmission)
                        }
                        currentEvent = ""
                        dataLines.setLength(0)
                    }
                }
            }
        }
    }

    private fun applyAuthHeaders(
        builder: Request.Builder,
        method: String,
        url: String,
        bodyJson: String?,
        deviceId: String
    ): String? = applyAuthHeadersForSlot(
        builder = builder,
        method = method,
        url = url,
        bodyJson = bodyJson,
        deviceId = deviceId,
        authMode = settings.webInboxAuthMode,
        authToken = settings.webInboxAuthToken
    )

    private fun applyAuthHeadersForSlot(
        builder: Request.Builder,
        method: String,
        url: String,
        bodyJson: String?,
        deviceId: String,
        authMode: String,
        authToken: String
    ): String? {
        return when (authMode.uppercase()) {
            AppConstants.AUTH_MODE_HMAC -> {
                if (settings.apiToken.isBlank() || settings.hmacSecret.isBlank()) {
                    return "API token and HMAC secret are required for HMAC mode"
                }
                val ts = System.currentTimeMillis().toString()
                val signedPayload = if (!bodyJson.isNullOrEmpty()) bodyJson else "$method:$url"
                val sig = HmacSigner.sign("$ts.$signedPayload", settings.hmacSecret)
                builder.header(AppConstants.HEADER_API_TOKEN, settings.apiToken)
                builder.header(AppConstants.HEADER_DEVICE_ID, deviceId)
                builder.header(AppConstants.HEADER_TIMESTAMP, ts)
                builder.header(AppConstants.HEADER_HMAC_SIGNATURE, sig)
                null
            }
            AppConstants.AUTH_MODE_BEARER -> {
                val token = authToken.ifBlank { settings.apiToken }
                if (token.isBlank()) return "Bearer token is required"
                builder.header("Authorization", "Bearer $token")
                null
            }
            AppConstants.AUTH_MODE_API_KEY -> {
                val token = authToken.ifBlank { settings.apiToken }
                if (token.isBlank()) return "API key is required"
                builder.header("X-Api-Key", token)
                null
            }
            AppConstants.AUTH_MODE_NONE -> null
            else -> null
        }
    }

    internal fun parseSubmissionsPayload(rawJson: String): Pair<List<FormSubmissionEntity>, String?> {
        if (rawJson.isBlank()) return emptyList<FormSubmissionEntity>() to null
        val root = JsonParser.parseString(rawJson)
        var serverTime: String? = null

        val array: JsonArray? = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> {
                val obj = root.asJsonObject
                serverTime = obj.stringOrNull("server_time") ?: obj.stringOrNull("time")
                listOf("submissions", "data", "items", "messages", "contacts", "entries", "results")
                    .firstNotNullOfOrNull { key ->
                        val el = obj.get(key)
                        if (el != null && el.isJsonArray) el.asJsonArray else null
                    }
            }
            else -> null
        }

        if (array == null) return emptyList<FormSubmissionEntity>() to serverTime

        val list = array.mapNotNull { el ->
            if (el.isJsonObject) mapJsonToEntity(el.asJsonObject) else null
        }
        return list to serverTime
    }

    internal fun parseSingleSubmission(rawJson: String): FormSubmissionEntity? {
        return try {
            val el = JsonParser.parseString(rawJson)
            if (el.isJsonObject) mapJsonToEntity(el.asJsonObject) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun mapJsonToEntity(obj: JsonObject): FormSubmissionEntity {
        val fieldsMap = linkedMapOf<String, String>()
        val nestedFields = obj.get("fields")
        if (nestedFields != null && nestedFields.isJsonObject) {
            for ((k, v) in nestedFields.asJsonObject.entrySet()) {
                val str = elementToString(v)
                if (str.isNotBlank()) fieldsMap[k] = str
            }
        } else {
            val metaKeys = setOf(
                "_id", "id", "status", "is_read", "isRead", "is_starred", "isStarred",
                "createdAt", "created_at", "updatedAt", "updated_at", "notes"
            )
            for ((k, v) in obj.entrySet()) {
                if (k !in metaKeys) {
                    val str = elementToString(v)
                    if (str.isNotBlank()) fieldsMap[k] = str
                }
            }
        }

        val id = obj.stringOrNull("_id")
            ?: obj.stringOrNull("id")
            ?: obj.stringOrNull("submission_id")
            ?: "sub_${UUID.nameUUIDFromBytes(obj.toString().toByteArray())}"

        val sourceName = obj.stringOrNull("source_name")
            ?: obj.stringOrNull("source")
            ?: obj.stringOrNull("website")
            ?: "Website Form"

        val formName = obj.stringOrNull("form_name")
            ?: obj.stringOrNull("form_type")
            ?: obj.stringOrNull("type")
            ?: sourceName

        val senderName = obj.stringOrNull("sender_name")
            ?: obj.stringOrNull("name")
            ?: obj.stringOrNull("full_name")
            ?: obj.stringOrNull("client_name")
            ?: fieldsMap["name"]
            ?: "Website Visitor"

        val senderEmail = obj.stringOrNull("sender_email")
            ?: obj.stringOrNull("email")
            ?: fieldsMap["email"]

        val senderPhone = obj.stringOrNull("sender_phone")
            ?: obj.stringOrNull("phone")
            ?: obj.stringOrNull("mobile")
            ?: fieldsMap["phone"]

        val subject = obj.stringOrNull("subject")
            ?: obj.stringOrNull("title")
            ?: obj.stringOrNull("project")
            ?: "$formName from $senderName"

        val message = obj.stringOrNull("message")
            ?: obj.stringOrNull("body")
            ?: obj.stringOrNull("details")
            ?: obj.stringOrNull("description")
            ?: fieldsMap.entries.joinToString("\n") { "${it.key}: ${it.value}" }

        val receivedIso = obj.stringOrNull("createdAt")
            ?: obj.stringOrNull("created_at")
            ?: obj.stringOrNull("timestamp")
            ?: Instant.now().toString()

        val createdMs = try {
            Instant.parse(receivedIso).toEpochMilli()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }

        val attachments = extractAttachments(obj, fieldsMap)

        return FormSubmissionEntity(
            id = id,
            sourceName = sourceName,
            formName = formName,
            senderName = senderName,
            senderEmail = senderEmail,
            senderPhone = senderPhone,
            subject = subject,
            message = message,
            fieldsJson = gson.toJson(fieldsMap),
            attachmentsJson = AttachmentItem.toJson(attachments),
            sourceUrl = obj.stringOrNull("source_url") ?: obj.stringOrNull("url"),
            status = obj.stringOrNull("status") ?: "NEW",
            isRead = obj.boolOrDefault("is_read", obj.boolOrDefault("isRead", false)),
            isStarred = obj.boolOrDefault("is_starred", obj.boolOrDefault("isStarred", false)),
            notes = obj.stringOrNull("notes"),
            receivedAtIso = receivedIso,
            createdAtMs = createdMs,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun extractAttachments(
        obj: JsonObject,
        fieldsMap: Map<String, String>
    ): List<AttachmentItem> {
        val list = mutableListOf<AttachmentItem>()
        val rawArr = obj.get("attachments") ?: obj.get("files")
        if (rawArr != null && rawArr.isJsonArray) {
            for (el in rawArr.asJsonArray) {
                if (!el.isJsonObject) continue
                val a = el.asJsonObject
                val url = a.stringOrNull("url") ?: a.stringOrNull("download_url") ?: continue
                val name = a.stringOrNull("name") ?: a.stringOrNull("filename") ?: "attachment"
                val mime = a.stringOrNull("mime_type") ?: a.stringOrNull("mimeType")
                    ?: a.stringOrNull("type") ?: "application/octet-stream"
                val size = try {
                    a.get("size")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
                } catch (_: Exception) {
                    0L
                }
                val id = a.stringOrNull("id") ?: "att_${UUID.nameUUIDFromBytes(url.toByteArray())}"
                list.add(AttachmentItem(id = id, name = name, mimeType = mime, size = size, url = url))
            }
        }
        // Fallback: support single image_url / file_url / photo_url fields from custom websites
        if (list.isEmpty()) {
            val singleKeys = listOf("image_url", "photo_url", "file_url", "attachment_url")
            for (k in singleKeys) {
                val url = obj.stringOrNull(k) ?: fieldsMap[k]
                if (!url.isNullOrBlank() && (url.startsWith("http") || url.startsWith("/"))) {
                    val mime = if (k.contains("image") || k.contains("photo")) "image/jpeg" else "application/octet-stream"
                    val name = url.substringAfterLast('/').substringBefore('?').ifBlank { "attachment" }
                    list.add(
                        AttachmentItem(
                            id = "att_${UUID.nameUUIDFromBytes(url.toByteArray())}",
                            name = name,
                            mimeType = mime,
                            size = 0L,
                            url = url
                        )
                    )
                }
            }
        }
        return list
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val el = get(key) ?: return null
        if (el.isJsonNull) return null
        return elementToString(el).takeIf { it.isNotBlank() }
    }

    private fun JsonObject.boolOrDefault(key: String, default: Boolean): Boolean {
        val el = get(key) ?: return default
        if (el.isJsonNull || !el.isJsonPrimitive) return default
        return try {
            el.asBoolean
        } catch (_: Exception) {
            default
        }
    }

    private fun elementToString(el: JsonElement): String {
        if (el.isJsonNull) return ""
        return if (el.isJsonPrimitive) el.asString.trim() else el.toString()
    }
}
