package com.example.model

import com.google.firebase.Timestamp
import java.io.Serializable

data class WatchTimeEntry(
    val id: String = "",
    val articleId: String = "",
    val articleTitle: String = "",
    val authorName: String = "",
    val category: String = "",
    val userId: String = "",
    val userName: String = "Citizen Reader",
    val userEmail: String = "",
    val durationSeconds: Long = 0L,
    val recordedAtMillis: Long = 0L,
    val createdAt: Timestamp? = null
) : Serializable {
    val effectiveTimestampMillis: Long
        get() = recordedAtMillis.takeIf { it > 0L }
            ?: createdAt?.toDate()?.time
            ?: 0L
}
