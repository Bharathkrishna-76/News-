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
data class CustomFontItem(
    @DocumentId val id: String = "",
    val name: String = "",
    val fileName: String = "",
    val format: String = "ttf",
    val fontDataBase64: String = "",
    val fileSizeBytes: Long = 0L,
    val createdBy: String = "",
    val createdAtMillis: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null
) : Serializable {
    val fileSizeLabel: String
        get() = if (fileSizeBytes >= 1024L) "${(fileSizeBytes / 1024L).coerceAtLeast(1L)} KB" else "$fileSizeBytes B"

    companion object {
        fun listToJsonString(items: List<CustomFontItem>): String {
            val arr = JSONArray()
            for (item in items) {
                if (item.id.isBlank() || item.name.isBlank() || item.fontDataBase64.isBlank()) continue
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("fileName", item.fileName)
                    put("format", item.format)
                    put("fontDataBase64", item.fontDataBase64)
                    put("fileSizeBytes", item.fileSizeBytes)
                    put("createdBy", item.createdBy)
                    put("createdAtMillis", item.createdAtMillis)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        fun listFromJsonString(raw: String?): List<CustomFontItem> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                val out = mutableListOf<CustomFontItem>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val name = obj.optString("name", "").trim()
                    val payload = obj.optString("fontDataBase64", "").trim()
                    if (id.isBlank() || name.isBlank() || payload.isBlank()) continue
                    out.add(
                        CustomFontItem(
                            id = id,
                            name = name,
                            fileName = obj.optString("fileName", "$name.ttf"),
                            format = obj.optString("format", "ttf").ifBlank { "ttf" },
                            fontDataBase64 = payload,
                            fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                            createdBy = obj.optString("createdBy", ""),
                            createdAtMillis = obj.optLong("createdAtMillis", 0L)
                        )
                    )
                }
                out
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}
