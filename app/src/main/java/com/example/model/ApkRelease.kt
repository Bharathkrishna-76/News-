package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import org.json.JSONArray
import org.json.JSONObject
import java.io.Serializable

@Keep
@IgnoreExtraProperties
data class ApkRelease(
    @DocumentId val id: String = "",
    val versionName: String = "",
    val versionCode: Int = 0,
    val packageName: String = "",
    val fileName: String = "",
    val fileSizeBytes: Long = 0L,
    val sha256Checksum: String = "",
    val driveFileId: String = "",
    val downloadUrl: String = "",
    val releaseTitle: String = "",
    val releaseNotes: String = "",
    val status: String = STATUS_STAGED,
    val mandatory: Boolean = false,
    val uploadedBy: String = "",
    val uploadedAtMillis: Long = 0L,
    val rolledOutAtMillis: Long = 0L,
    val rolledBackAtMillis: Long = 0L,
    val rollbackReason: String = "",
    @ServerTimestamp val updatedAt: Timestamp? = null
) : Serializable {

    val isStaged: Boolean get() = status.equals(STATUS_STAGED, ignoreCase = true)
    val isActive: Boolean get() = status.equals(STATUS_ACTIVE, ignoreCase = true)
    val isRolledBack: Boolean get() = status.equals(STATUS_ROLLED_BACK, ignoreCase = true)
    val isArchived: Boolean get() = status.equals(STATUS_ARCHIVED, ignoreCase = true)

    fun formattedSize(): String {
        if (fileSizeBytes <= 0L) return "Unknown size"
        val kb = fileSizeBytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) String.format(java.util.Locale.US, "%.2f MB", mb)
        else String.format(java.util.Locale.US, "%.0f KB", kb)
    }

    fun shortChecksum(): String =
        if (sha256Checksum.length > 12) "${sha256Checksum.take(12)}..." else sha256Checksum

    companion object {
        const val STATUS_STAGED = "STAGED"
        const val STATUS_ACTIVE = "ACTIVE"
        const val STATUS_ROLLED_BACK = "ROLLED_BACK"
        const val STATUS_ARCHIVED = "ARCHIVED"

        val ALLOWED_STATUSES = setOf(STATUS_STAGED, STATUS_ACTIVE, STATUS_ROLLED_BACK, STATUS_ARCHIVED)

        fun normalizeStatus(raw: String?): String {
            val upper = raw.orEmpty().trim().uppercase()
            return if (upper in ALLOWED_STATUSES) upper else STATUS_STAGED
        }

        fun listToJsonString(releases: List<ApkRelease>): String {
            val arr = JSONArray()
            releases.forEach { item ->
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("versionName", item.versionName)
                    put("versionCode", item.versionCode)
                    put("packageName", item.packageName)
                    put("fileName", item.fileName)
                    put("fileSizeBytes", item.fileSizeBytes)
                    put("sha256Checksum", item.sha256Checksum)
                    put("driveFileId", item.driveFileId)
                    put("downloadUrl", item.downloadUrl)
                    put("releaseTitle", item.releaseTitle)
                    put("releaseNotes", item.releaseNotes)
                    put("status", item.status)
                    put("mandatory", item.mandatory)
                    put("uploadedBy", item.uploadedBy)
                    put("uploadedAtMillis", item.uploadedAtMillis)
                    put("rolledOutAtMillis", item.rolledOutAtMillis)
                    put("rolledBackAtMillis", item.rolledBackAtMillis)
                    put("rollbackReason", item.rollbackReason)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        fun listFromJsonString(json: String?): List<ApkRelease> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                val out = mutableListOf<ApkRelease>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val versionName = obj.optString("versionName", "").trim()
                    val downloadUrl = obj.optString("downloadUrl", "").trim()
                    if (id.isBlank() || versionName.isBlank() || downloadUrl.isBlank()) continue
                    out.add(
                        ApkRelease(
                            id = id,
                            versionName = versionName,
                            versionCode = obj.optInt("versionCode", 0),
                            packageName = obj.optString("packageName", ""),
                            fileName = obj.optString("fileName", ""),
                            fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                            sha256Checksum = obj.optString("sha256Checksum", ""),
                            driveFileId = obj.optString("driveFileId", ""),
                            downloadUrl = downloadUrl,
                            releaseTitle = obj.optString("releaseTitle", ""),
                            releaseNotes = obj.optString("releaseNotes", ""),
                            status = normalizeStatus(obj.optString("status", STATUS_STAGED)),
                            mandatory = obj.optBoolean("mandatory", false),
                            uploadedBy = obj.optString("uploadedBy", ""),
                            uploadedAtMillis = obj.optLong("uploadedAtMillis", 0L),
                            rolledOutAtMillis = obj.optLong("rolledOutAtMillis", 0L),
                            rolledBackAtMillis = obj.optLong("rolledBackAtMillis", 0L),
                            rollbackReason = obj.optString("rollbackReason", "")
                        )
                    )
                }
                out.sortedByDescending { it.uploadedAtMillis }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}
