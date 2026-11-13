package com.example.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable

data class ArticleComment(
    val id: String = "",
    val articleId: String = "",
    val articleTitle: String = "",
    val userName: String = "Citizen Reader",
    val userEmail: String = "",
    val userId: String = "",
    val commentText: String = "",
    val clientTimestampMillis: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null
) : Serializable {
    val createdAtMillis: Long
        get() = createdAt?.toDate()?.time
            ?: clientTimestampMillis.takeIf { it > 0L }
            ?: System.currentTimeMillis()
}
